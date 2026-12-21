// Phone cost of an audio-cleanup model on ONNX Runtime (#165, #166): DeepFilterNet3's three ONNX graphs,
// VoxLock's chunk model, and the 16 -> 48 -> 16 kHz resampling DF3 needs, optionally while a speech
// engine's encoder decodes on other threads (the cleanup runs during dictation, next to the model).
//
//   ort_hop_bench df3 <enc.onnx> <erb_dec.onnx> <df_dec.onnx> [--frames T] [opts]
//   ort_hop_bench df3s <df3_stream.onnx> [--frames T] [opts]
//   ort_hop_bench voxlock <enroll.onnx> <chunk.onnx> [--frames K] [--hop 128|256] [opts]
//   ort_hop_bench resample [opts]
//   ort_hop_bench embed <speaker_model.onnx> [--frames T] [opts]
// opts: --seconds S (each phase, default 20)  --threads N (cleanup's intra-op threads, default 1)
//       --load <encoder.onnx> [--load-threads 2] [--load-frames 800]: a NeMo encoder (audio_signal
//       [1, 80, F], length [1]) decoding 8 s of features in a loop on its own session.
//
// DF3 runs at 48 kHz in 10 ms frames: --frames T feeds T frames per call (1 = a call per frame, as a
// streaming loop with the exported graphs would; 10 = one 100 ms app hop per call). The exported graphs
// carry no GRU state between calls, so this measures the compute per frame, not a working denoiser.
// df3s is the stateful export the app runs (#169, tools/df3-export): one graph, 48 kHz audio and its
// state in, cleaned audio and the next state out (STFT, features and resynthesis included), the state
// carried call to call as in the app, the attenuation limit at 6 dB.
// VoxLock's chunk model takes K 8 ms frames per call (wav of (K - 1) * 128 + 512 samples) with its LSTM
// state; 12 is one 100 ms app hop, 5 is 40 ms. #186: --hop 256 for the distilled students with 16 ms frames
// (wav of (K - 1) * 256 + 512; 6 frames is one 100 ms hop); the LSTM state's shape is read from the model.
//
// embed (#187): a speaker-verification model on T 10 ms frames (default 300, 3 s), once per dictation at the
// voice lock. Input 0 of rank 2 is a waveform [1, T * 160] (ReDimNet2); of rank 3, features [1, T, 80]
// (kaldi fbank: CAM++, WeSpeaker), or [1, 80, T] when its middle dim is fixed at 80. The feature front end
// itself (a few ms of fbank) isn't timed.
//
// Phases: the load alone, the cleanup alone, both at once. Per phase it prints each side's median and
// p90 ms per call, its real-time factor (wall time per call / audio per call) and its CPU use as % of one
// core (thread CPU time / audio time). Inputs are random: cost doesn't depend on the values.

#include <onnxruntime_cxx_api.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <random>
#include <string>
#include <thread>
#include <vector>
#include <time.h>

namespace {

double now_s() {
  return std::chrono::duration<double>(std::chrono::steady_clock::now().time_since_epoch()).count();
}

double thread_cpu_s() {
  timespec ts;
  clock_gettime(CLOCK_THREAD_CPUTIME_ID, &ts);
  return ts.tv_sec + ts.tv_nsec * 1e-9;
}

struct Stats {
  std::vector<double> ms;
  double cpu_s = 0, wall_s = 0, audio_s = 0;
  void print(const char* who, const char* phase) const {
    if (ms.empty()) return;
    std::vector<double> v = ms;
    std::sort(v.begin(), v.end());
    double med = v[v.size() / 2], p90 = v[std::min(v.size() - 1, v.size() * 9 / 10)];
    std::printf("%-8s %-10s calls %5zu  median %8.3f ms  p90 %8.3f ms  RTF %.3f  CPU %5.1f %% of a core\n", who, phase,
                v.size(), med, p90, wall_s / audio_s, 100.0 * cpu_s / audio_s);
  }
};

Ort::Value tensor(std::vector<float>& data, const std::vector<int64_t>& shape) {
  auto mem = Ort::MemoryInfo::CreateCpu(OrtArenaAllocator, OrtMemTypeDefault);
  return Ort::Value::CreateTensor<float>(mem, data.data(), data.size(), shape.data(), shape.size());
}

std::vector<float> random_vec(size_t n, float scale, unsigned seed) {
  std::mt19937 rng(seed);
  std::normal_distribution<float> d(0.f, scale);
  std::vector<float> v(n);
  for (auto& x : v) x = d(rng);
  return v;
}

Ort::SessionOptions options(int threads) {
  Ort::SessionOptions so;
  so.SetIntraOpNumThreads(threads);
  so.SetInterOpNumThreads(1);
  so.SetGraphOptimizationLevel(GraphOptimizationLevel::ORT_ENABLE_ALL);
  if (threads == 1) so.AddConfigEntry("session.intra_op.allow_spinning", "0");
  return so;
}

std::vector<std::string> names(Ort::Session& s, bool in) {
  Ort::AllocatorWithDefaultOptions a;
  std::vector<std::string> out;
  size_t n = in ? s.GetInputCount() : s.GetOutputCount();
  for (size_t i = 0; i < n; i++) out.push_back((in ? s.GetInputNameAllocated(i, a) : s.GetOutputNameAllocated(i, a)).get());
  return out;
}

std::vector<const char*> cstrs(const std::vector<std::string>& v) {
  std::vector<const char*> out;
  for (auto& s : v) out.push_back(s.c_str());
  return out;
}

// One unit of work and how much audio it stands for.
struct Work {
  virtual ~Work() = default;
  virtual void run() = 0;
  virtual double audio_s() const = 0;
};

struct Df3 : Work {
  Ort::Session enc, erb, df;
  int T;
  std::vector<float> erb_in, spec_in;
  std::vector<std::string> enc_out, erb_in_names, df_in_names, erb_out_names, df_out_names;
  Df3(Ort::Env& env, const char* e, const char* r, const char* d, int threads, int frames)
      : enc(env, e, options(threads)), erb(env, r, options(threads)), df(env, d, options(threads)), T(frames) {
    erb_in = random_vec(T * 32, 0.5f, 1);
    spec_in = random_vec(2 * T * 96, 0.1f, 2);
    enc_out = names(enc, false);
    erb_in_names = names(erb, true);
    df_in_names = names(df, true);
    erb_out_names = names(erb, false);
    df_out_names = names(df, false);
  }
  // A non-owning view of an encoder output, as the next graph's input.
  static Ort::Value view(Ort::Value& v) {
    auto info = v.GetTensorTypeAndShapeInfo();
    auto shape = info.GetShape();
    auto mem = Ort::MemoryInfo::CreateCpu(OrtArenaAllocator, OrtMemTypeDefault);
    return Ort::Value::CreateTensor<float>(mem, v.GetTensorMutableData<float>(), info.GetElementCount(), shape.data(),
                                           shape.size());
  }
  std::vector<Ort::Value> feed(std::vector<Ort::Value>& out, const std::vector<std::string>& wanted) {
    std::vector<Ort::Value> in;
    for (auto& n : wanted) {
      size_t j = std::find(enc_out.begin(), enc_out.end(), n) - enc_out.begin();
      if (j == enc_out.size()) {
        std::fprintf(stderr, "no encoder output %s\n", n.c_str());
        std::exit(2);
      }
      in.push_back(view(out[j]));
    }
    return in;
  }
  void run() override {
    std::vector<Ort::Value> in;
    in.push_back(tensor(erb_in, {1, 1, T, 32}));
    in.push_back(tensor(spec_in, {1, 2, T, 96}));
    const char* in_names[] = {"feat_erb", "feat_spec"};
    auto on = cstrs(enc_out);
    auto out = enc.Run(Ort::RunOptions{nullptr}, in_names, in.data(), 2, on.data(), on.size());
    auto ein = feed(out, erb_in_names);
    auto en = cstrs(erb_in_names);
    auto eon = cstrs(erb_out_names);
    erb.Run(Ort::RunOptions{nullptr}, en.data(), ein.data(), ein.size(), eon.data(), eon.size());
    auto din = feed(out, df_in_names);
    auto dn = cstrs(df_in_names);
    auto don = cstrs(df_out_names);
    df.Run(Ort::RunOptions{nullptr}, dn.data(), din.data(), din.size(), don.data(), don.size());
  }
  double audio_s() const override { return T * 0.01; }
};

struct Df3Stream : Work {
  Ort::Session s;
  int T;
  std::vector<float> audio, state, lim{6.f};
  Df3Stream(Ort::Env& env, const char* path, int threads, int frames)
      : s(env, path, options(threads)), T(frames), audio(random_vec(frames * 480, 0.05f, 7)) {
    auto shape = s.GetInputTypeInfo(1).GetTensorTypeAndShapeInfo().GetShape();
    state.assign(shape[0], 0.f);
  }
  void run() override {
    std::vector<Ort::Value> in;
    in.push_back(tensor(audio, {(int64_t)audio.size()}));
    in.push_back(tensor(state, {(int64_t)state.size()}));
    in.push_back(tensor(lim, {1}));
    const char* in_names[] = {"audio", "state", "atten_lim_db"};
    const char* out_names[] = {"enhanced", "new_state"};
    auto out = s.Run(Ort::RunOptions{nullptr}, in_names, in.data(), 3, out_names, 2);
    std::memcpy(state.data(), out[1].GetTensorData<float>(), state.size() * 4);
  }
  double audio_s() const override { return T * 0.01; }
};

struct VoxLock : Work {
  Ort::Session enroll, chunk;
  int K, hop;
  std::vector<float> wav, h, c;
  std::vector<int64_t> state_shape;
  std::vector<Ort::Value> voice;
  std::vector<std::vector<float>> voice_data;
  std::vector<std::vector<int64_t>> voice_shape;
  VoxLock(Ort::Env& env, const char* e, const char* ch, int threads, int frames, int hop_)
      : enroll(env, e, options(threads)), chunk(env, ch, options(threads)), K(frames), hop(hop_) {
    auto sample = random_vec(48000, 0.05f, 3);
    auto in = tensor(sample, {1, 48000});
    const char* in_name[] = {"enroll"};
    const char* out_names[] = {"enroll_n", "k", "v"};
    double t0 = now_s();
    auto out = enroll.Run(Ort::RunOptions{nullptr}, in_name, &in, 1, out_names, 3);
    std::printf("voxlock enroll (once per voice sample): %.1f ms\n", (now_s() - t0) * 1000);
    for (auto& o : out) {
      auto info = o.GetTensorTypeAndShapeInfo();
      voice_shape.push_back(info.GetShape());
      const float* p = o.GetTensorData<float>();
      voice_data.emplace_back(p, p + info.GetElementCount());
    }
    for (size_t i = 0; i < 3; i++) voice.push_back(tensor(voice_data[i], voice_shape[i]));
    wav = random_vec((K - 1) * hop + 512, 0.05f, 4);
    Ort::AllocatorWithDefaultOptions alloc;
    for (size_t i = 0; i < chunk.GetInputCount(); i++)
      if (std::string(chunk.GetInputNameAllocated(i, alloc).get()) == "h")
        state_shape = chunk.GetInputTypeInfo(i).GetTensorTypeAndShapeInfo().GetShape();
    size_t n = 1;
    for (auto d : state_shape) n *= d;
    std::printf("voxlock state [%lld, %lld, %lld], hop %d\n", (long long)state_shape[0], (long long)state_shape[1],
                (long long)state_shape[2], hop);
    h.assign(n, 0.f);
    c.assign(n, 0.f);
  }
  void run() override {
    std::vector<Ort::Value> in;
    in.push_back(tensor(wav, {1, (int64_t)wav.size()}));
    for (size_t i = 0; i < 3; i++) in.push_back(tensor(voice_data[i], voice_shape[i]));
    in.push_back(tensor(h, state_shape));
    in.push_back(tensor(c, state_shape));
    const char* in_names[] = {"wav", "enroll_n", "k", "v", "h", "c"};
    const char* out_names[] = {"frames", "h_out", "c_out"};
    auto out = chunk.Run(Ort::RunOptions{nullptr}, in_names, in.data(), 6, out_names, 3);
    std::memcpy(h.data(), out[1].GetTensorData<float>(), h.size() * 4);
    std::memcpy(c.data(), out[2].GetTensorData<float>(), c.size() * 4);
  }
  double audio_s() const override { return K * hop / 16000.0; }
};

struct Embed : Work {
  Ort::Session s;
  int T;
  std::vector<float> in;
  std::vector<int64_t> shape;
  std::string in_name, out_name;
  Embed(Ort::Env& env, const char* path, int threads, int frames) : s(env, path, options(threads)), T(frames) {
    Ort::AllocatorWithDefaultOptions alloc;
    in_name = s.GetInputNameAllocated(0, alloc).get();
    out_name = s.GetOutputNameAllocated(0, alloc).get();
    auto dims = s.GetInputTypeInfo(0).GetTensorTypeAndShapeInfo().GetShape();
    if (dims.size() == 2) shape = {1, (int64_t)T * 160};
    else if (dims.size() == 3 && dims[1] == 80) shape = {1, 80, T};
    else if (dims.size() == 3) shape = {1, T, 80};
    else {
      std::fprintf(stderr, "embed: input of rank %zu not supported\n", dims.size());
      std::exit(2);
    }
    in = random_vec(shape.size() == 2 ? T * 160 : T * 80, dims.size() == 2 ? 0.05f : 1.f, 8);
  }
  void run() override {
    auto x = tensor(in, shape);
    const char* in_names[] = {in_name.c_str()};
    const char* out_names[] = {out_name.c_str()};
    s.Run(Ort::RunOptions{nullptr}, in_names, &x, 1, out_names, 1);
  }
  double audio_s() const override { return T * 0.01; }
};

// Windowed-sinc polyphase resampler, 16 -> 48 -> 16 kHz, 48 taps per phase: what a cleanup at 48 kHz
// adds around the 16 kHz mic. One call = one 100 ms hop through both directions.
struct Resample : Work {
  static constexpr int L = 3, TAPS = 48 * L;
  std::vector<float> h, x, up, hist_up, hist_dn, y;
  Resample() : h(TAPS), x(random_vec(1600, 0.1f, 5)), up(4800), hist_up(48 + 1600), hist_dn(TAPS + 4800), y(1600) {
    for (int i = 0; i < TAPS; i++) {
      double t = (i - (TAPS - 1) / 2.0) / L;
      double s = t == 0 ? 1.0 : std::sin(M_PI * t) / (M_PI * t);
      double w = 0.5 - 0.5 * std::cos(2 * M_PI * i / (TAPS - 1));
      h[i] = (float)(s * w);
    }
  }
  void run() override {
    std::copy(x.begin(), x.end(), hist_up.begin() + 48);
    for (int n = 0; n < 1600; n++)
      for (int p = 0; p < L; p++) {
        float acc = 0;
        for (int k = 0; k < 48; k++) acc += h[p + k * L] * hist_up[48 + n - k];
        up[n * L + p] = acc;
      }
    std::copy(hist_up.end() - 48, hist_up.end(), hist_up.begin());
    std::copy(up.begin(), up.end(), hist_dn.begin() + TAPS);
    for (int n = 0; n < 1600; n++) {
      float acc = 0;
      for (int k = 0; k < TAPS; k++) acc += h[k] * hist_dn[TAPS + n * L - k];
      y[n] = acc / L;
    }
    std::copy(hist_dn.end() - TAPS, hist_dn.end(), hist_dn.begin());
  }
  double audio_s() const override { return 0.1; }
};

struct Encoder : Work {
  Ort::Session s;
  int F;
  std::vector<float> feats;
  Encoder(Ort::Env& env, const char* path, int threads, int frames)
      : s(env, path, options(threads)), F(frames), feats(random_vec(80 * frames, 1.f, 6)) {}
  void run() override {
    auto mem = Ort::MemoryInfo::CreateCpu(OrtArenaAllocator, OrtMemTypeDefault);
    std::vector<int64_t> len{F};
    int64_t len_shape[] = {1};
    std::vector<Ort::Value> in;
    in.push_back(tensor(feats, {1, 80, F}));
    in.push_back(Ort::Value::CreateTensor<int64_t>(mem, len.data(), 1, len_shape, 1));
    const char* in_names[] = {"audio_signal", "length"};
    const char* out_names[] = {"outputs", "encoded_lengths"};
    auto out = s.Run(Ort::RunOptions{nullptr}, in_names, in.data(), 2, out_names, 2);
    (void)out;
  }
  double audio_s() const override { return F * 0.01; }
};

void loop(Work& w, double seconds, std::atomic<bool>* stop, Stats& st) {
  for (int i = 0; i < 3; i++) w.run();  // warm-up
  double c0 = thread_cpu_s(), t0 = now_s();
  while ((stop ? !stop->load() : true) && now_s() - t0 < seconds) {
    double a = now_s();
    w.run();
    st.ms.push_back((now_s() - a) * 1000);
    st.audio_s += w.audio_s();
  }
  st.wall_s = now_s() - t0;
  st.cpu_s = thread_cpu_s() - c0;
}

}  // namespace

int main(int argc, char** argv) {
  if (argc < 2) {
    std::fprintf(stderr, "usage: see the header of ort_hop_bench.cpp\n");
    return 2;
  }
  std::string mode = argv[1];
  std::vector<std::string> pos;
  double seconds = 20;
  int threads = 1, frames = -1, load_threads = 2, load_frames = 800, hop = 128;
  const char* load = nullptr;
  for (int i = 2; i < argc; i++) {
    std::string a = argv[i];
    if (a == "--seconds") seconds = std::atof(argv[++i]);
    else if (a == "--threads") threads = std::atoi(argv[++i]);
    else if (a == "--frames") frames = std::atoi(argv[++i]);
    else if (a == "--load") load = argv[++i];
    else if (a == "--load-threads") load_threads = std::atoi(argv[++i]);
    else if (a == "--load-frames") load_frames = std::atoi(argv[++i]);
    else if (a == "--hop") hop = std::atoi(argv[++i]);
    else pos.push_back(a);
  }
  if (hop != 128 && hop != 256) {
    std::fprintf(stderr, "--hop must be 128 or 256\n");
    return 2;
  }
  Ort::Env env(ORT_LOGGING_LEVEL_WARNING, "c165");
  Work* w = nullptr;
  if (mode == "df3" && pos.size() == 3) w = new Df3(env, pos[0].c_str(), pos[1].c_str(), pos[2].c_str(), threads, frames > 0 ? frames : 1);
  else if (mode == "df3s" && pos.size() == 1) w = new Df3Stream(env, pos[0].c_str(), threads, frames > 0 ? frames : 10);
  else if (mode == "voxlock" && pos.size() == 2) w = new VoxLock(env, pos[0].c_str(), pos[1].c_str(), threads, frames > 0 ? frames : 1600 / hop, hop);
  else if (mode == "resample") w = new Resample();
  else if (mode == "embed" && pos.size() == 1) w = new Embed(env, pos[0].c_str(), threads, frames > 0 ? frames : 300);
  else {
    std::fprintf(stderr, "bad arguments\n");
    return 2;
  }
  std::printf("%s: %.1f ms of audio per call, %d thread(s)\n", mode.c_str(), w->audio_s() * 1000, threads);
  Encoder* enc = load ? new Encoder(env, load, load_threads, load_frames) : nullptr;
  if (enc) {
    Stats a;
    loop(*enc, seconds, nullptr, a);
    a.print("engine", "alone");
  }
  {
    Stats b;
    loop(*w, seconds, nullptr, b);
    b.print(mode.c_str(), "alone");
  }
  if (enc) {
    Stats a, b;
    std::atomic<bool> stop{false};
    std::thread t([&] { loop(*enc, seconds + 5, &stop, a); });
    std::this_thread::sleep_for(std::chrono::seconds(1));
    loop(*w, seconds, nullptr, b);
    stop = true;
    t.join();
    a.print("engine", "together");
    b.print(mode.c_str(), "together");
  }
  return 0;
}
