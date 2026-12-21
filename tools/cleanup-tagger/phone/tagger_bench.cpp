// Phone latency of the cleanup tagger (#167) on the app's ONNX Runtime (1.28): one forward pass per
// utterance, as the app would run it on each Final.
//
//   tagger_bench <tagger.int8.onnx> <ids.txt> [--threads N] [--reps R]
//
// ids.txt: one utterance per line, its Granite BPE ids separated by spaces (tagger_model.py dump-ids
// writes it from a jsonl set). Each line runs R times after a warm-up pass over the file; the program
// prints the median and p90 ms per call over every line and rep, and the same for lines grouped by
// token count (<= 16, 17-32, 33-64, > 64).

#include <onnxruntime_cxx_api.h>

#include <algorithm>
#include <chrono>
#include <cstdio>
#include <fstream>
#include <map>
#include <sstream>
#include <string>
#include <vector>

namespace {

double now_ms() {
  return std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now().time_since_epoch()).count();
}

void report(const char* name, std::vector<double> v) {
  if (v.empty()) return;
  std::sort(v.begin(), v.end());
  std::printf("%-8s n=%-5zu median %.2f ms  p90 %.2f ms  max %.2f ms\n", name, v.size(), v[v.size() / 2],
              v[std::min(v.size() - 1, v.size() * 9 / 10)], v.back());
}

}  // namespace

int main(int argc, char** argv) {
  if (argc < 3) {
    std::fprintf(stderr, "usage: tagger_bench <tagger.onnx> <ids.txt> [--threads N] [--reps R]\n");
    return 2;
  }
  int threads = 1, reps = 5;
  for (int i = 3; i + 1 < argc; i += 2) {
    std::string a = argv[i];
    if (a == "--threads") threads = std::atoi(argv[i + 1]);
    else if (a == "--reps") reps = std::atoi(argv[i + 1]);
  }
  std::vector<std::vector<int64_t>> lines;
  std::ifstream in(argv[2]);
  for (std::string line; std::getline(in, line);) {
    std::istringstream ss(line);
    std::vector<int64_t> ids;
    for (int64_t x; ss >> x;) ids.push_back(x);
    if (!ids.empty()) lines.push_back(ids);
  }
  Ort::Env env(ORT_LOGGING_LEVEL_WARNING, "tagger_bench");
  Ort::SessionOptions so;
  so.SetIntraOpNumThreads(threads);
  so.SetInterOpNumThreads(1);
  so.SetGraphOptimizationLevel(GraphOptimizationLevel::ORT_ENABLE_ALL);
  double t0 = now_ms();
  Ort::Session session(env, argv[1], so);
  std::printf("load %.1f ms, %zu utterances, %d threads, %d reps\n", now_ms() - t0, lines.size(), threads, reps);
  Ort::MemoryInfo mem = Ort::MemoryInfo::CreateCpu(OrtArenaAllocator, OrtMemTypeDefault);
  const char* in_names[] = {"ids"};
  const char* out_names[] = {"logits"};
  auto run = [&](std::vector<int64_t>& ids) {
    int64_t shape[2] = {1, (int64_t)ids.size()};
    Ort::Value x = Ort::Value::CreateTensor<int64_t>(mem, ids.data(), ids.size(), shape, 2);
    double t = now_ms();
    auto out = session.Run(Ort::RunOptions{nullptr}, in_names, &x, 1, out_names, 1);
    return now_ms() - t;
  };
  for (auto& ids : lines) run(ids);  // warm-up
  std::vector<double> all;
  std::map<int, std::vector<double>> by;
  for (int r = 0; r < reps; r++) {
    for (auto& ids : lines) {
      double ms = run(ids);
      all.push_back(ms);
      int n = ids.size();
      by[n <= 16 ? 16 : n <= 32 ? 32 : n <= 64 ? 64 : 999].push_back(ms);
    }
  }
  report("all", all);
  const char* names[] = {"<=16", "17-32", "33-64", ">64"};
  int keys[] = {16, 32, 64, 999};
  for (int k = 0; k < 4; k++) report(names[k], by[keys[k]]);
  return 0;
}
