#include "openvr_driver.h"
#include <winsock2.h>
#include <ws2tcpip.h>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <memory>
#include <mutex>
#include <string>
#include <thread>

namespace {
constexpr unsigned short kPosePort = 8766;
constexpr uint32_t kEyeWidth = 960;
constexpr uint32_t kEyeHeight = 1080;

class StormVRDisplay final : public vr::IVRDisplayComponent {
public:
    bool IsDisplayOnDesktop() override { return true; }
    bool IsDisplayRealDisplay() override { return false; }
    void GetRecommendedRenderTargetSize(uint32_t* width, uint32_t* height) override {
        *width = kEyeWidth * 2; *height = kEyeHeight;
    }
    void GetEyeOutputViewport(vr::EVREye eye, uint32_t* x, uint32_t* y,
                              uint32_t* width, uint32_t* height) override {
        *x = eye == vr::Eye_Left ? 0 : kEyeWidth;
        *y = 0; *width = kEyeWidth; *height = kEyeHeight;
    }
    void GetProjectionRaw(vr::EVREye, float* left, float* right,
                         float* top, float* bottom) override {
        *left = -1.0f; *right = 1.0f; *top = -1.0f; *bottom = 1.0f;
    }
    vr::DistortionCoordinates_t ComputeDistortion(vr::EVREye, float u, float v) override {
        vr::DistortionCoordinates_t result{};
        for (int i = 0; i < 2; ++i) {
            result.rfRed[i] = i == 0 ? u : v;
            result.rfGreen[i] = i == 0 ? u : v;
            result.rfBlue[i] = i == 0 ? u : v;
        }
        return result;
    }
    void GetWindowBounds(int32_t* x, int32_t* y, uint32_t* width, uint32_t* height) override {
        *x = 0; *y = 0; *width = kEyeWidth * 2; *height = kEyeHeight;
    }
    bool ComputeInverseDistortion(vr::HmdVector2_t*, vr::EVREye, uint32_t, float, float) override {
        return false;
    }
};

class StormVRHmd final : public vr::ITrackedDeviceServerDriver {
public:
    StormVRHmd() = default;
    vr::EVRInitError Activate(uint32_t objectId) override {
        deviceIndex_ = objectId;
        auto properties = vr::VRProperties()->TrackedDeviceToPropertyContainer(objectId);
        vr::VRProperties()->SetStringProperty(properties, vr::Prop_ModelNumber_String, "StormVR Phone HMD");
        vr::VRProperties()->SetStringProperty(properties, vr::Prop_ManufacturerName_String, "StormVR");
        vr::VRProperties()->SetStringProperty(properties, vr::Prop_SerialNumber_String, "STORMVR-PHONE-001");
        vr::VRProperties()->SetFloatProperty(properties, vr::Prop_UserIpdMeters_Float, 0.064f);
        vr::VRProperties()->SetFloatProperty(properties, vr::Prop_DisplayFrequency_Float, 72.0f);
        vr::VRProperties()->SetFloatProperty(properties, vr::Prop_SecondsFromVsyncToPhotons_Float, 0.02f);
        vr::VRProperties()->SetBoolProperty(properties, vr::Prop_IsOnDesktop_Bool, false);
        active_.store(true);
        poseThread_ = std::thread(&StormVRHmd::PoseLoop, this);
        return vr::VRInitError_None;
    }
    void Deactivate() override {
        active_.store(false);
        if (poseThread_.joinable()) poseThread_.join();
        deviceIndex_ = vr::k_unTrackedDeviceIndexInvalid;
    }
    void EnterStandby() override {}
    void* GetComponent(const char* version) override {
        if (std::strcmp(version, vr::IVRDisplayComponent_Version) == 0) return &display_;
        return nullptr;
    }
    void DebugRequest(const char*, char* response, uint32_t size) override {
        if (size) response[0] = '\0';
    }
    vr::DriverPose_t GetPose() override { return CurrentPose(); }

private:
    vr::DriverPose_t CurrentPose() {
        vr::DriverPose_t pose{};
        pose.qWorldFromDriverRotation.w = 1.0;
        pose.qDriverFromHeadRotation.w = 1.0;
        {
            std::lock_guard<std::mutex> lock(poseMutex_);
            pose.qRotation.w = qw_;
            pose.qRotation.x = qx_;
            pose.qRotation.y = qy_;
            pose.qRotation.z = qz_;
        }
        pose.vecPosition[0] = 0.0;
        pose.vecPosition[1] = 0.0;
        pose.vecPosition[2] = 0.0;
        pose.poseIsValid = true;
        pose.deviceIsConnected = true;
        pose.result = vr::TrackingResult_Running_OK;
        pose.shouldApplyHeadModel = true;
        return pose;
    }

    void PoseLoop() {
        WSADATA data{};
        if (WSAStartup(MAKEWORD(2, 2), &data) != 0) return;
        SOCKET socketHandle = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP);
        if (socketHandle == INVALID_SOCKET) { WSACleanup(); return; }
        sockaddr_in address{};
        address.sin_family = AF_INET;
        address.sin_port = htons(kPosePort);
        address.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
        u_long nonBlocking = 1;
        ioctlsocket(socketHandle, FIONBIO, &nonBlocking);
        if (bind(socketHandle, reinterpret_cast<sockaddr*>(&address), sizeof(address)) == SOCKET_ERROR) {
            closesocket(socketHandle); WSACleanup(); return;
        }

        while (active_.load()) {
            float values[4]{};
            const int received = recv(socketHandle, reinterpret_cast<char*>(values), sizeof(values), 0);
            if (received == sizeof(values)) {
                const double norm = std::sqrt(double(values[0])*values[0] + double(values[1])*values[1] +
                                               double(values[2])*values[2] + double(values[3])*values[3]);
                if (std::isfinite(norm) && norm > 0.98 && norm < 1.02) {
                    std::lock_guard<std::mutex> lock(poseMutex_);
                    qx_ = values[0]; qy_ = values[1]; qz_ = values[2]; qw_ = values[3];
                }
            }
            vr::VRServerDriverHost()->TrackedDevicePoseUpdated(deviceIndex_, CurrentPose(), sizeof(vr::DriverPose_t));
            std::this_thread::sleep_for(std::chrono::milliseconds(5));
        }
        closesocket(socketHandle);
        WSACleanup();
    }

    StormVRDisplay display_;
    std::atomic<bool> active_{false};
    uint32_t deviceIndex_{vr::k_unTrackedDeviceIndexInvalid};
    std::thread poseThread_;
    std::mutex poseMutex_;
    double qx_{0}, qy_{0}, qz_{0}, qw_{1};
};

class StormVRProvider final : public vr::IServerTrackedDeviceProvider {
public:
    vr::EVRInitError Init(vr::IVRDriverContext* context) override {
        VR_INIT_SERVER_DRIVER_CONTEXT(context);
        hmd_ = std::make_unique<StormVRHmd>();
        if (!vr::VRServerDriverHost()->TrackedDeviceAdded("STORMVR-PHONE-001", vr::TrackedDeviceClass_HMD, hmd_.get()))
            return vr::VRInitError_Driver_Unknown;
        return vr::VRInitError_None;
    }
    void Cleanup() override { hmd_.reset(); }
    const char* const* GetInterfaceVersions() override { return vr::k_InterfaceVersions; }
    void RunFrame() override {}
    bool ShouldBlockStandbyMode() override { return false; }
    void EnterStandby() override {}
    void LeaveStandby() override {}
private:
    std::unique_ptr<StormVRHmd> hmd_;
};

StormVRProvider g_provider;
}

extern "C" __declspec(dllexport) void* HmdDriverFactory(const char* interfaceName, int* returnCode) {
    if (interfaceName && std::strcmp(interfaceName, vr::IServerTrackedDeviceProvider_Version) == 0)
        return &g_provider;
    if (returnCode) *returnCode = vr::VRInitError_Init_InterfaceNotFound;
    return nullptr;
}
