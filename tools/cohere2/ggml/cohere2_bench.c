// cohere2_bench: load one transcribe.cpp GGUF once, transcribe a list of
// 16 kHz mono PCM16 WAVs with a per-clip language, and print one JSON line
// per clip (text, wall time, transcribe.cpp's mel/encode/decode split) plus
// a summary line with the model load time.
//
// usage: cohere2_bench MODEL LIST THREADS [--auto] [--clean] [--words] [--warmup N]
//   LIST: one clip per line, "<id>\t<language>\t<wav path>"
//   --auto   ignore the listed language (the model's auto mode)
//   --clean  clean transcript style (default verbatim)
//   --words  ask for word timestamps (default none: text only)
//   --warmup N  untimed runs of the first clip before timing (default 1)
#include <transcribe.h>

#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

static double now_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return ts.tv_sec * 1e3 + ts.tv_nsec / 1e6;
}

static void quiet_log(transcribe_log_level level, const char * msg, void * ud) {
    (void) ud;
    if (level == TRANSCRIBE_LOG_LEVEL_WARN || level == TRANSCRIBE_LOG_LEVEL_ERROR) {
        fputs(msg, stderr);
    }
}

// Minimal RIFF reader: PCM16 mono 16 kHz only.
static float * read_wav(const char * path, int * n_out) {
    FILE * f = fopen(path, "rb");
    if (!f) return NULL;
    unsigned char hdr[12];
    if (fread(hdr, 1, 12, f) != 12 || memcmp(hdr, "RIFF", 4) || memcmp(hdr + 8, "WAVE", 4)) { fclose(f); return NULL; }
    int ok_fmt = 0;
    for (;;) {
        unsigned char ch[8];
        if (fread(ch, 1, 8, f) != 8) break;
        uint32_t sz = ch[4] | ch[5] << 8 | ch[6] << 16 | (uint32_t) ch[7] << 24;
        if (!memcmp(ch, "fmt ", 4)) {
            unsigned char fmt[16];
            if (sz < 16 || fread(fmt, 1, 16, f) != 16) break;
            int format = fmt[0] | fmt[1] << 8, chans = fmt[2] | fmt[3] << 8;
            uint32_t rate = fmt[4] | fmt[5] << 8 | fmt[6] << 16 | (uint32_t) fmt[7] << 24;
            int bits = fmt[14] | fmt[15] << 8;
            ok_fmt = format == 1 && chans == 1 && rate == 16000 && bits == 16;
            fseek(f, sz - 16 + (sz & 1), SEEK_CUR);
        } else if (!memcmp(ch, "data", 4)) {
            if (!ok_fmt) break;
            int n = sz / 2;
            int16_t * s = malloc(sz);
            float * x = malloc(sizeof(float) * n);
            if (fread(s, 2, n, f) != (size_t) n) { free(s); free(x); break; }
            for (int i = 0; i < n; ++i) x[i] = s[i] / 32768.0f;
            free(s);
            fclose(f);
            *n_out = n;
            return x;
        } else {
            fseek(f, sz + (sz & 1), SEEK_CUR);
        }
    }
    fclose(f);
    return NULL;
}

static void json_str(const char * s) {
    putchar('"');
    for (; *s; ++s) {
        unsigned char c = (unsigned char) *s;
        if (c == '"' || c == '\\') printf("\\%c", c);
        else if (c == '\n') fputs("\\n", stdout);
        else if (c < 0x20) printf("\\u%04x", c);
        else putchar(c);
    }
    putchar('"');
}

int main(int argc, char ** argv) {
    if (argc < 4) {
        fprintf(stderr, "usage: %s MODEL LIST THREADS [--auto] [--clean] [--words] [--warmup N]\n", argv[0]);
        return 2;
    }
    int auto_lang = 0, clean = 0, words = 0, warmup = 1;
    for (int i = 4; i < argc; ++i) {
        if (!strcmp(argv[i], "--auto")) auto_lang = 1;
        else if (!strcmp(argv[i], "--clean")) clean = 1;
        else if (!strcmp(argv[i], "--words")) words = 1;
        else if (!strcmp(argv[i], "--warmup") && i + 1 < argc) warmup = atoi(argv[++i]);
        else { fprintf(stderr, "unknown arg %s\n", argv[i]); return 2; }
    }
    transcribe_log_set(quiet_log, NULL);

    enum { MAX_CLIPS = 256 };
    static char ids[MAX_CLIPS][128], langs[MAX_CLIPS][16], paths[MAX_CLIPS][1024];
    int n_clips = 0;
    FILE * lf = fopen(argv[2], "r");
    if (!lf) { perror(argv[2]); return 1; }
    char line[1400];
    while (n_clips < MAX_CLIPS && fgets(line, sizeof line, lf)) {
        if (sscanf(line, "%127[^\t]\t%15[^\t]\t%1023[^\n]", ids[n_clips], langs[n_clips], paths[n_clips]) == 3) n_clips++;
    }
    fclose(lf);

    struct transcribe_model_load_params lp;
    transcribe_model_load_params_init(&lp);
    lp.backend = TRANSCRIBE_BACKEND_CPU;
    struct transcribe_model * model = NULL;
    double t0 = now_ms();
    if (transcribe_model_load_file(argv[1], &lp, &model) != TRANSCRIBE_OK) { fprintf(stderr, "load failed\n"); return 1; }
    struct transcribe_session_params sp;
    transcribe_session_params_init(&sp);
    sp.n_threads = atoi(argv[3]);
    struct transcribe_session * sess = NULL;
    if (transcribe_session_init(model, &sp, &sess) != TRANSCRIBE_OK) { fprintf(stderr, "session failed\n"); return 1; }
    double load_ms = now_ms() - t0;

    struct transcribe_run_params rp;
    transcribe_run_params_init(&rp);
    rp.timestamps = words ? TRANSCRIBE_TIMESTAMPS_WORD : TRANSCRIBE_TIMESTAMPS_NONE;
    rp.transcript_style = clean ? TRANSCRIBE_TRANSCRIPT_STYLE_CLEAN : TRANSCRIBE_TRANSCRIPT_STYLE_VERBATIM;

    double sum_audio = 0, sum_wall = 0, sum_mel = 0, sum_enc = 0, sum_dec = 0;
    for (int w = 0; w < warmup && n_clips > 0; ++w) {
        int n = 0;
        float * x = read_wav(paths[0], &n);
        if (!x) { fprintf(stderr, "bad wav %s\n", paths[0]); return 1; }
        rp.language = auto_lang ? NULL : langs[0];
        transcribe_run(sess, x, n, &rp);
        free(x);
    }
    for (int i = 0; i < n_clips; ++i) {
        int n = 0;
        float * x = read_wav(paths[i], &n);
        if (!x) { fprintf(stderr, "bad wav %s\n", paths[i]); return 1; }
        rp.language = auto_lang ? NULL : langs[i];
        transcribe_reset_timings(sess);
        double t = now_ms();
        transcribe_status st = transcribe_run(sess, x, n, &rp);
        double wall = now_ms() - t;
        free(x);
        struct transcribe_timings tm;
        transcribe_timings_init(&tm);
        transcribe_get_timings(sess, &tm);
        double dur = n / 16000.0;
        sum_audio += dur; sum_wall += wall; sum_mel += tm.mel_ms; sum_enc += tm.encode_ms; sum_dec += tm.decode_ms;
        printf("{\"id\": ");
        json_str(ids[i]);
        printf(", \"language\": ");
        json_str(langs[i]);
        printf(", \"status\": %d, \"duration_s\": %.3f, \"wall_ms\": %.2f, \"mel_ms\": %.2f, \"encode_ms\": %.2f, "
               "\"decode_ms\": %.2f, \"text\": ",
               (int) st, dur, wall, tm.mel_ms, tm.encode_ms, tm.decode_ms);
        json_str(st == TRANSCRIBE_OK ? transcribe_full_text(sess) : "");
        printf("}\n");
        fflush(stdout);
    }
    printf("{\"summary\": true, \"model\": ");
    json_str(argv[1]);
    printf(", \"threads\": %d, \"auto\": %d, \"clean\": %d, \"words\": %d, \"clips\": %d, \"load_ms\": %.1f, "
           "\"audio_s\": %.3f, \"wall_s\": %.3f, \"rtf\": %.5f, \"mel_s\": %.3f, \"encode_s\": %.3f, \"decode_s\": %.3f, "
           "\"version\": ",
           sp.n_threads, auto_lang, clean, words, n_clips, load_ms, sum_audio, sum_wall / 1e3, sum_wall / 1e3 / sum_audio,
           sum_mel / 1e3, sum_enc / 1e3, sum_dec / 1e3);
    json_str(transcribe_version_commit());
    printf("}\n");
    transcribe_session_free(sess);
    transcribe_model_free(model);
    return 0;
}
