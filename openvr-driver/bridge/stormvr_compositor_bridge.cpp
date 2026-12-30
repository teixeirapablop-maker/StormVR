#include <winsock2.h>
#include <ws2tcpip.h>
#include <d3d11.h>
#include <dxgi.h>
#include "openvr.h"
#include <windows.h>
#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <cstring>
#include <iostream>
#include <thread>
#include <vector>

#pragma comment(lib, "ws2_32.lib")
#pragma comment(lib, "d3d11.lib")
#pragma comment(lib, "dxgi.lib")

namespace {
constexpr unsigned short kPort = 8767;
constexpr int kFrameDelayMs = 33;
std::atomic<bool> g_running{true};

bool SendAll(SOCKET socket, const char* data, size_t length) {
    size_t sent = 0;
    while (sent < length) {
        const int n = send(socket, data + sent, static_cast<int>(std::min<size_t>(length - sent, 1 << 20)), 0);
        if (n <= 0) return false;
        sent += static_cast<size_t>(n);
    }
    return true;
}

struct EyeFrame {
    ID3D11Texture2D* staging = nullptr;
    UINT width = 0;
    UINT height = 0;
    UINT rowBytes = 0;
};

bool PrepareEye(ID3D11Device* device, ID3D11DeviceContext* context,
                vr::IVRCompositor* compositor, vr::EVREye eye, EyeFrame& frame) {
    ID3D11ShaderResourceView* view = nullptr;
    const auto error = compositor->GetMirrorTextureD3D11(eye, device, reinterpret_cast<void**>(&view));
    if (error != vr::VRCompositorError_None || !view) return false;

    ID3D11Resource* resource = nullptr;
    view->GetResource(&resource);
    compositor->ReleaseMirrorTextureD3D11(view);
    if (!resource) return false;

    auto* texture = static_cast<ID3D11Texture2D*>(resource);
    D3D11_TEXTURE2D_DESC desc{};
    texture->GetDesc(&desc);
    if (desc.Width < 32 || desc.Height < 32 || desc.SampleDesc.Count != 1) {
        resource->Release();
        return false;
    }

    if (!frame.staging || frame.width != desc.Width || frame.height != desc.Height) {
        if (frame.staging) frame.staging->Release();
        D3D11_TEXTURE2D_DESC stagingDesc = desc;
        stagingDesc.BindFlags = 0;
        stagingDesc.MiscFlags = 0;
        stagingDesc.Usage = D3D11_USAGE_STAGING;
        stagingDesc.CPUAccessFlags = D3D11_CPU_ACCESS_READ;
        if (FAILED(device->CreateTexture2D(&stagingDesc, nullptr, &frame.staging))) {
            frame.staging = nullptr;
            resource->Release();
            return false;
        }
        frame.width = desc.Width;
        frame.height = desc.Height;
        frame.rowBytes = desc.Width * 4;
    }

    context->CopyResource(frame.staging, texture);
    resource->Release();
    return true;
}

bool ReadEyeInto(ID3D11DeviceContext* context, EyeFrame& frame,
                  std::vector<uint8_t>& sideBySide, UINT destinationWidth,
                  UINT xOffsetPixels) {
    if (!frame.staging || destinationWidth < xOffsetPixels + frame.width) return false;
    D3D11_MAPPED_SUBRESOURCE mapped{};
    if (FAILED(context->Map(frame.staging, 0, D3D11_MAP_READ, 0, &mapped))) return false;
    const size_t destinationStride = static_cast<size_t>(destinationWidth) * 4;
    const size_t destinationOffset = static_cast<size_t>(xOffsetPixels) * 4;
    for (UINT y = 0; y < frame.height; ++y) {
        std::memcpy(sideBySide.data() + static_cast<size_t>(y) * destinationStride + destinationOffset,
                    static_cast<const uint8_t*>(mapped.pData) + static_cast<size_t>(y) * mapped.RowPitch,
                    frame.rowBytes);
    }
    context->Unmap(frame.staging, 0);
    return true;
}

SOCKET WaitForClient() {
    SOCKET server = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
    if (server == INVALID_SOCKET) return INVALID_SOCKET;
    sockaddr_in address{};
    address.sin_family = AF_INET;
    address.sin_port = htons(kPort);
    address.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    BOOL reuse = TRUE;
    setsockopt(server, SOL_SOCKET, SO_REUSEADDR, reinterpret_cast<const char*>(&reuse), sizeof(reuse));
    if (bind(server, reinterpret_cast<sockaddr*>(&address), sizeof(address)) == SOCKET_ERROR ||
        listen(server, 1) == SOCKET_ERROR) {
        closesocket(server);
        return INVALID_SOCKET;
    }
    SOCKET client = accept(server, nullptr, nullptr);
    closesocket(server);
    return client;
}
}

int wmain() {
    WSADATA winsock{};
    if (WSAStartup(MAKEWORD(2, 2), &winsock) != 0) return 10;

    vr::EVRInitError initError = vr::VRInitError_None;
    vr::VR_Init(&initError, vr::VRApplication_Background);
    if (initError != vr::VRInitError_None) {
        std::cerr << "SteamVR initialization failed: " << vr::VR_GetVRInitErrorAsEnglishDescription(initError) << std::endl;
        WSACleanup();
        return 11;
    }

    vr::IVRCompositor* compositor = nullptr;
    for (int attempt = 0; attempt < 60 && !compositor; ++attempt) {
        compositor = vr::VRCompositor();
        if (!compositor) std::this_thread::sleep_for(std::chrono::milliseconds(500));
    }
    if (!compositor) {
        std::cerr << "SteamVR compositor is unavailable." << std::endl;
        vr::VR_Shutdown();
        WSACleanup();
        return 12;
    }

    D3D_FEATURE_LEVEL featureLevel{};
    ID3D11Device* device = nullptr;
    ID3D11DeviceContext* context = nullptr;
    const D3D_FEATURE_LEVEL levels[] = { D3D_FEATURE_LEVEL_11_1, D3D_FEATURE_LEVEL_11_0, D3D_FEATURE_LEVEL_10_1 };
    HRESULT hr = D3D11CreateDevice(nullptr, D3D_DRIVER_TYPE_HARDWARE, nullptr, D3D11_CREATE_DEVICE_BGRA_SUPPORT,
                                   levels, ARRAYSIZE(levels), D3D11_SDK_VERSION, &device, &featureLevel, &context);
    if (FAILED(hr)) {
        hr = D3D11CreateDevice(nullptr, D3D_DRIVER_TYPE_WARP, nullptr, D3D11_CREATE_DEVICE_BGRA_SUPPORT,
                               levels + 1, ARRAYSIZE(levels) - 1, D3D11_SDK_VERSION, &device, &featureLevel, &context);
    }
    if (FAILED(hr)) {
        std::cerr << "Could not create a D3D11 device." << std::endl;
        vr::VR_Shutdown();
        WSACleanup();
        return 13;
    }

    SOCKET client = WaitForClient();
    if (client == INVALID_SOCKET) {
        context->Release(); device->Release(); vr::VR_Shutdown(); WSACleanup();
        return 14;
    }

    EyeFrame left, right;
    std::vector<uint8_t> sideBySide;
    UINT packedWidth = 0;
    UINT packedHeight = 0;
    while (g_running.load()) {
        const bool leftOk = PrepareEye(device, context, compositor, vr::Eye_Left, left);
        const bool rightOk = PrepareEye(device, context, compositor, vr::Eye_Right, right);
        if (!leftOk || !rightOk || left.width != right.width || left.height != right.height) {
            std::this_thread::sleep_for(std::chrono::milliseconds(100));
            continue;
        }

        const UINT width = left.width * 2;
        const UINT height = left.height;
        const size_t payloadSize = static_cast<size_t>(width) * height * 4;
        if (width != packedWidth || height != packedHeight) {
            sideBySide.resize(payloadSize);
            packedWidth = width;
            packedHeight = height;
        }
        // Copy each eye directly into its final SBS location, avoiding two
        // intermediate eye buffers and a second full-frame packing pass.
        if (!ReadEyeInto(context, left, sideBySide, width, 0) ||
            !ReadEyeInto(context, right, sideBySide, width, left.width)) {
            std::this_thread::sleep_for(std::chrono::milliseconds(20));
            continue;
        }

        const UINT rowBytes = width * 4;

        // SVR1: magic, width, height, payload byte count, then tightly packed BGRA pixels.
        uint8_t header[16] = { 'S','V','R','1' };
        const uint32_t payloadBytes = static_cast<uint32_t>(sideBySide.size());
        std::memcpy(header + 4, &width, 4);
        std::memcpy(header + 8, &height, 4);
        std::memcpy(header + 12, &payloadBytes, 4);
        if (!SendAll(client, reinterpret_cast<const char*>(header), sizeof(header)) ||
            !SendAll(client, reinterpret_cast<const char*>(sideBySide.data()), sideBySide.size())) break;

        std::this_thread::sleep_for(std::chrono::milliseconds(kFrameDelayMs));
    }

    closesocket(client);
    if (left.staging) left.staging->Release();
    if (right.staging) right.staging->Release();
    context->Release();
    device->Release();
    vr::VR_Shutdown();
    WSACleanup();
    return 0;
}
