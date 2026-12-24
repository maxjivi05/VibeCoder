#include <dlfcn.h>

#include <initializer_list>

#define OPENCL_FUNCTIONS(X) \
    X(clBuildProgram) X(clCreateBuffer) X(clCreateBufferWithProperties) X(clCreateCommandQueue) \
    X(clCreateContext) X(clCreateImage) X(clCreateKernel) X(clCreateProgramWithBinary) \
    X(clCreateProgramWithSource) X(clCreateSubBuffer) X(clEnqueueBarrierWithWaitList) X(clEnqueueCopyBuffer) \
    X(clEnqueueFillBuffer) X(clEnqueueMapBuffer) X(clEnqueueMarkerWithWaitList) X(clEnqueueNDRangeKernel) \
    X(clEnqueueReadBuffer) X(clEnqueueUnmapMemObject) X(clEnqueueWriteBuffer) X(clFinish) X(clFlush) \
    X(clGetDeviceIDs) X(clGetDeviceInfo) X(clGetEventProfilingInfo) X(clGetKernelInfo) \
    X(clGetKernelSubGroupInfo) X(clGetKernelWorkGroupInfo) X(clGetPlatformInfo) X(clGetProgramBuildInfo) \
    X(clGetProgramInfo) X(clReleaseEvent) X(clReleaseKernel) X(clReleaseMemObject) X(clReleaseProgram) \
    X(clSetKernelArg) X(clWaitForEvents)

namespace {
void* driver() {
    static void* const library = [] {
        for (const char* name : {"libOpenCL.so", "/vendor/lib64/libOpenCL.so", "/system/vendor/lib64/libOpenCL.so", "libOpenCL-pixel.so"}) {
            if (void* found = dlopen(name, RTLD_NOW | RTLD_LOCAL)) return found;
        }
        return static_cast<void*>(nullptr);
    }();
    return library;
}

void* find(const char* name) {
    return driver() ? dlsym(driver(), name) : nullptr;
}
}

#define FORWARD(name)                                                                                          \
    extern "C" __attribute__((visibility("hidden"))) void* target_##name = nullptr;                            \
    extern "C" __attribute__((naked, visibility("hidden"))) void name() {                                      \
        __asm__("adrp x16, target_" #name "\n ldr x16, [x16, :lo12:target_" #name "]\n br x16\n");             \
    }

OPENCL_FUNCTIONS(FORWARD)

extern "C" __attribute__((visibility("hidden"))) int clGetPlatformIDs(unsigned count, void** platforms, unsigned* found) {
    static const bool ready = [] {
        bool complete = driver() != nullptr;
#define RESOLVE(name) complete = (target_##name = find(#name)) != nullptr && complete;
        OPENCL_FUNCTIONS(RESOLVE)
        return complete;
    }();
    using Real = int (*)(unsigned, void**, unsigned*);
    const auto real = ready ? reinterpret_cast<Real>(find("clGetPlatformIDs")) : nullptr;
    if (real) return real(count, platforms, found);
    if (found) *found = 0;
    return -1001;
}
