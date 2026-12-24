#include "vocab.h"

#include "clip_merges.hpp"
#include "qwen_merges.hpp"
#include "umt5.hpp"

namespace {
template <size_t N>
std::string text(const unsigned char (&data)[N]) {
    return std::string(reinterpret_cast<const char*>(data), N);
}
}

std::string load_clip_merges() { return text(clip_merges_utf8_c_str); }
std::string load_qwen2_merges() { return text(qwen2_merges_utf8_c_str); }
std::string load_umt5_tokenizer_json() { return text(umt5_tokenizer_json_str); }
std::string load_mistral_merges() { return {}; }
std::string load_mistral_vocab_json() { return {}; }
std::string load_t5_tokenizer_json() { return {}; }
std::string load_gemma_merges() { return {}; }
std::string load_gemma_vocab_json() { return {}; }
std::string load_gemma2_merges() { return {}; }
std::string load_gemma2_vocab_json() { return {}; }
std::string load_gpt_oss_merges() { return {}; }
std::string load_gpt_oss_vocab_json() { return {}; }
