load("//litert:litert.bzl", "litert_cc_lib")

# NPU Bridge — shared library wrapping LiteRT-LM + QNN delegate
litert_cc_lib(
    name = "npu_bridge_so",
    srcs = ["npu_bridge.cpp"],
    hdrs = ["npu_bridge.h"],
    copts = [
        "-O3",
        "-ffast-math",
        "-march=armv9-a+crypto+sve2+bf16+i8mm",
        "-mtune=cortex-x925",
        "-fomit-frame-pointer",
        "-fno-exceptions",
        "-fno-rtti",
        "-Wno-unused-parameter",
        "-fvisibility=hidden",
    ],
    linkopts = [
        "-llog",
        "-landroid",
        "-ljnigraphics",
    ],
    deps = [
        "//litert/llm:engine",
        "//litert/delegates/qnn:qnn_delegate",
        # QNN dispatch library paths configured via --define
    ],
    tags = ["qnn"],
    visibility = ["//visibility:public"],
)
