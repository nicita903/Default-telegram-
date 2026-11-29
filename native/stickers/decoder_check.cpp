// Targeted native decoder check. Fixtures are test-only and never enter the Telegram picker.
#include "bridge.cpp"
#include <vpx/vpx_encoder.h>
#include <vpx/vp8cx.h>
#include <cstdio>

namespace {
using Bytes = std::vector<uint8_t>;
Bytes cat(std::initializer_list<Bytes> arrays) { Bytes b; for (const auto& a : arrays) b.insert(b.end(), a.begin(), a.end()); return b; }
Bytes idBytes(uint64_t id) { Bytes b; do { b.insert(b.begin(), uint8_t(id)); id >>= 8; } while (id); return b; }
Bytes elem(uint64_t id, const Bytes& payload) {
    auto b = idBytes(id); uint64_t size = payload.size();
    int count = 1; while (size >= ((uint64_t(1) << (7 * count)) - 1)) ++count;
    size |= uint64_t(1) << (7 * count);
    for (int i = count - 1; i >= 0; --i) b.push_back(uint8_t(size >> (i * 8)));
    b.insert(b.end(), payload.begin(), payload.end()); return b;
}
Bytes uintElement(uint64_t id, uint64_t value) { return elem(id, idBytes(value)); }
Bytes textElement(uint64_t id, const std::string& text) { return elem(id, Bytes(text.begin(), text.end())); }
void write(const std::string& path, const Bytes& bytes) { std::ofstream f(path, std::ios::binary); f.write(reinterpret_cast<const char*>(bytes.data()), bytes.size()); if (!f) throw std::runtime_error("check output"); }
std::vector<Bytes> encode(bool alpha) {
    vpx_codec_ctx_t encoder{};
    vpx_codec_enc_cfg_t cfg{};
    if (vpx_codec_enc_config_default(vpx_codec_vp9_cx(), &cfg, 0) != VPX_CODEC_OK) throw std::runtime_error("encoder config");
    cfg.g_w = cfg.g_h = 32; cfg.g_threads = 1; cfg.g_lag_in_frames = 0; cfg.g_timebase = {1, 30};
    cfg.rc_min_quantizer = cfg.rc_max_quantizer = 0; cfg.rc_target_bitrate = 1000;
    if (vpx_codec_enc_init(&encoder, vpx_codec_vp9_cx(), &cfg, 0) != VPX_CODEC_OK) throw std::runtime_error("encoder init");
    vpx_codec_control(&encoder, VP9E_SET_LOSSLESS, 1);
    vpx_image_t image{}; if (!vpx_img_alloc(&image, VPX_IMG_FMT_I420, 32, 32, 1)) throw std::runtime_error("test image");
    std::vector<Bytes> frames;
    try {
        for (int frame = 0; frame < 3; ++frame) {
            for (int y = 0; y < 32; ++y) for (int x = 0; x < 32; ++x) {
                const uint8_t opacity[] = {0, 128, 255, 64};
                image.planes[0][y * image.stride[0] + x] = alpha ? opacity[((x + frame * 8) % 32) / 8] : uint8_t(70 + frame * 40 + y);
            }
            for (int y = 0; y < 16; ++y) for (int x = 0; x < 16; ++x) {
                image.planes[1][y * image.stride[1] + x] = alpha ? 128 : 90;
                image.planes[2][y * image.stride[2] + x] = alpha ? 128 : 180;
            }
            if (vpx_codec_encode(&encoder, &image, frame, 1, VPX_EFLAG_FORCE_KF, VPX_DL_GOOD_QUALITY) != VPX_CODEC_OK) throw std::runtime_error("test encode");
            vpx_codec_iter_t it = nullptr;
            while (const auto *packet = vpx_codec_get_cx_data(&encoder, &it)) if (packet->kind == VPX_CODEC_CX_FRAME_PKT) {
                const auto *data = static_cast<const uint8_t*>(packet->data.frame.buf);
                frames.emplace_back(data, data + packet->data.frame.sz);
            }
        }
    } catch (...) { vpx_img_free(&image); vpx_codec_destroy(&encoder); throw; }
    vpx_img_free(&image); vpx_codec_destroy(&encoder);
    if (frames.size() != 3) throw std::runtime_error("test packet count");
    return frames;
}
Bytes fixture(bool alpha) {
    const auto color = encode(false), opacity = encode(true);
    Bytes blocks;
    for (int i = 0; i < 3; ++i) {
        int time = i * 33; Bytes block{0x81, uint8_t(time >> 8), uint8_t(time), 0x80};
        block.insert(block.end(), color[i].begin(), color[i].end());
        auto group = elem(0xA0, cat({elem(0xA1, block), alpha ? elem(0x75A1, elem(0xA6, cat({uintElement(0xEE, 1), elem(0xA5, opacity[i])}))) : Bytes{}}));
        blocks.insert(blocks.end(), group.begin(), group.end());
    }
    return cat({elem(0x1A45DFA3, cat({uintElement(0x4286, 1), uintElement(0x42F7, 1), uintElement(0x42F2, 4), uintElement(0x42F3, 8), textElement(0x4282, "webm"), uintElement(0x4287, 4), uintElement(0x4285, 2)})),
        elem(0x18538067, cat({elem(0x1549A966, uintElement(0x2AD7B1, 1000000)),
            elem(0x1654AE6B, elem(0xAE, cat({uintElement(0xD7, 1), uintElement(0x73C5, 1), uintElement(0x83, 1), textElement(0x86, "V_VP9"), uintElement(0x23E383, 33333333),
                uintElement(0x55EE, alpha ? 1 : 0), elem(0xE0, cat({uintElement(0xB0, 32), uintElement(0xBA, 32), uintElement(0x53C0, alpha ? 1 : 0)}))}))),
            elem(0x1F43B675, cat({uintElement(0xE7, 0), blocks}))}))});
}
void checkVideo(const std::string& directory) {
    auto data = fixture(true); auto path = directory + "/alpha.webm"; write(path, data);
    Sticker s; loadWebm(s, path);
    AndroidBitmapInfo info{}; info.width = info.height = 32; info.stride = 128; info.format = ANDROID_BITMAP_FORMAT_RGBA_8888;
    Bytes pixels(32 * 32 * 4), first;
    for (int f = 0; f < 3; ++f) {
        render(s, f * 33, pixels.data(), info);
        unsigned transparent = 0, semi = 0, opaque = 0;
        for (int y = 0; y < 32; ++y) for (int x = 0; x < 32; ++x) {
            const uint8_t expected[] = {0, 128, 255, 64}; auto a = pixels[(y * 32 + x) * 4 + 3];
            if (a != expected[((x + f * 8) % 32) / 8]) throw std::runtime_error("alpha mismatch");
            transparent += a == 0; semi += a > 0 && a < 255; opaque += a == 255;
            for (int c = 0; c < 3; ++c) if (pixels[(y * 32 + x) * 4 + c] > a) throw std::runtime_error("not premultiplied");
        }
        std::printf("VP9 frame=%d transparent=%u semitransparent=%u opaque=%u PASS\n", f, transparent, semi, opaque);
        if (f == 0) { first = pixels; write(directory + "/alpha-frame.rgba", pixels); }
    }
    render(s, int64_t(std::ceil(s.duration)), pixels.data(), info);
    if (first != pixels) throw std::runtime_error("loop mismatch");
    std::printf("VP9 loop and independent alpha stream PASS\n");
    auto opaquePath = directory + "/opaque.webm"; write(opaquePath, fixture(false)); Sticker opaque; loadWebm(opaque, opaquePath);
    render(opaque, 0, pixels.data(), info);
    for (size_t i = 3; i < pixels.size(); i += 4) if (pixels[i] != 255) throw std::runtime_error("opaque mismatch");
    data.resize(data.size() - 4); write(directory + "/truncated.webm", data);
    bool rejected = false; try { Sticker invalid; loadWebm(invalid, directory + "/truncated.webm"); } catch (...) { rejected = true; }
    if (!rejected) throw std::runtime_error("truncated accepted");
    std::printf("Opaque VP9 and truncated-file rejection PASS\n");
}
void checkTgs(const std::string& path) {
    Sticker s; loadTgs(s, path, "decoder-check");
    AndroidBitmapInfo info{}; info.width = info.height = 128; info.stride = 512; info.format = ANDROID_BITMAP_FORMAT_RGBA_8888;
    Bytes first(128 * 128 * 4), middle(first.size());
    render(s, 0, first.data(), info); render(s, int64_t(s.duration / 2), middle.data(), info);
    unsigned transparent = 0, painted = 0;
    for (size_t i = 3; i < middle.size(); i += 4) { transparent += middle[i] == 0; painted += middle[i] > 0; }
    if (!transparent || !painted || first == middle) throw std::runtime_error("TGS motion/alpha");
    std::printf("TGS Telegram rlottie fps=%.2f duration=%.2f transparent=%u painted=%u changing frames PASS\n", s.fps, s.duration, transparent, painted);
}
}
int main(int argc, char **argv) {
    try {
        if (argc != 3) throw std::runtime_error("usage: default_sticker_check directory fixture.tgs");
        checkVideo(argv[1]); checkTgs(argv[2]); std::printf("ALL STICKER DECODER CHECKS PASSED\n"); return 0;
    } catch (const std::exception& e) { std::fprintf(stderr, "STICKER CHECK FAILED: %s\n", e.what()); return 1; }
}
