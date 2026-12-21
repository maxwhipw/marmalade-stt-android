// cohere2_serve: load one transcribe.cpp GGUF once, then transcribe audio sent on stdin, one request at a time,
// for the asr-bench harness (asrbench/cohere2.py's GGUF backend runs each VAD segment through it).
//
// usage: cohere2_serve MODEL THREADS
// request  (stdin):  "<language|-> <verbatim|clean> <n>\n" then n float32 samples (16 kHz mono, native byte order);
//                    "-" is auto-detect
// response (stdout): "<status> <bytes>\n" then the text's bytes (UTF-8). Status is transcribe_run's: 0 OK,
//                    18 output truncated and 19 repetition stopped also carry the text decoded so far.
// It prints "ready\n" once the model is loaded and exits on end of input.
#include <transcribe.h>

#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static void quiet_log(transcribe_log_level level, const char * msg, void * ud) {
    (void) ud;
    if (level == TRANSCRIBE_LOG_LEVEL_ERROR) fputs(msg, stderr);
}

int main(int argc, char ** argv) {
    if (argc != 3) {
        fprintf(stderr, "usage: %s MODEL THREADS\n", argv[0]);
        return 2;
    }
    transcribe_log_set(quiet_log, NULL);
    struct transcribe_model_load_params lp;
    transcribe_model_load_params_init(&lp);
    lp.backend = TRANSCRIBE_BACKEND_CPU;
    struct transcribe_model * model = NULL;
    if (transcribe_model_load_file(argv[1], &lp, &model) != TRANSCRIBE_OK) { fprintf(stderr, "load failed\n"); return 1; }
    struct transcribe_session_params sp;
    transcribe_session_params_init(&sp);
    sp.n_threads = atoi(argv[2]);
    struct transcribe_session * sess = NULL;
    if (transcribe_session_init(model, &sp, &sess) != TRANSCRIBE_OK) { fprintf(stderr, "session failed\n"); return 1; }
    fputs("ready\n", stdout);
    fflush(stdout);

    char lang[32], mode[16];
    long n;
    float * x = NULL;
    long cap = 0;
    while (scanf("%31s %15s %ld", lang, mode, &n) == 3) {
        if (getchar() != '\n' || n < 0) { fprintf(stderr, "bad request\n"); return 1; }
        if (n > cap) {
            cap = n;
            x = realloc(x, sizeof(float) * (size_t) cap);
            if (!x) { fprintf(stderr, "out of memory\n"); return 1; }
        }
        if (fread(x, sizeof(float), (size_t) n, stdin) != (size_t) n) { fprintf(stderr, "short read\n"); return 1; }
        struct transcribe_run_params rp;
        transcribe_run_params_init(&rp);
        rp.timestamps = TRANSCRIBE_TIMESTAMPS_NONE;
        rp.language = strcmp(lang, "-") ? lang : NULL;
        rp.transcript_style = strcmp(mode, "clean") ? TRANSCRIBE_TRANSCRIPT_STYLE_VERBATIM
                                                    : TRANSCRIBE_TRANSCRIPT_STYLE_CLEAN;
        transcribe_status st = transcribe_run(sess, x, (int) n, &rp);
        int has_text = st == TRANSCRIBE_OK || st == TRANSCRIBE_ERR_OUTPUT_TRUNCATED ||
                       st == TRANSCRIBE_ERR_OUTPUT_REPETITION;
        const char * text = has_text ? transcribe_full_text(sess) : "";
        printf("%d %zu\n", (int) st, strlen(text));
        fputs(text, stdout);
        fflush(stdout);
    }
    free(x);
    transcribe_session_free(sess);
    transcribe_model_free(model);
    return 0;
}
