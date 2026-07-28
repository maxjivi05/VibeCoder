# Layer 1: NPU Acceleration Build Instructions

To compile the LiteRT-LM framework with the Qualcomm QNN Delegate for the Snapdragon 8 Elite Gen 5, follow these steps on your Ubuntu host.

## Prerequisites
- Android NDK r28b+ installed.
- Bazel 9.1.1 (via Bazelisk).
- Qualcomm AI Engine Direct SDK (QNN SDK) extracted to `/opt/qcom/qnn-sdk`. *(Note: Replace with your actual path once licensed).*

## Environment Setup
Ensure your `WORKSPACE` or `MODULE.bazel` is configured to pull `litert-lm` and point to the Android NDK.

Set the QNN SDK path in your environment:
```bash
export QNN_SDK_ROOT=/opt/qcom/qnn-sdk
```

## Compilation Command
Run the following Bazel command to compile the `npu_bridge_so` library with the QNN delegate enabled, targeting the `arm64-v8a` architecture.

```bash
bazel build -c opt \
  --config=android_arm64 \
  --define litert_qnn=true \
  --define qnn_sdk_path=$QNN_SDK_ROOT \
  --copt="-O3" \
  --copt="-ffast-math" \
  //app/src/main/cpp:npu_bridge_so
```

## Deployment
Once compiled, Bazel will generate the native shared libraries. You must copy these into your project's `jniLibs` directory:

```
bazel-bin/app/src/main/cpp/libnpu_bridge.so
bazel-bin/external/qnn/libQnnHtp.so
bazel-bin/external/qnn/libQnnCpu.so
bazel-bin/external/qnn/dispatch_api.so
```
