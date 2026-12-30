cmake_minimum_required(VERSION 3.20)
project(StormVROpenVRDriver LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_WINDOWS_EXPORT_ALL_SYMBOLS OFF)

set(OPENVR_COMMIT "89a78f2224fae83a99334ee87609be92daed17f1")
set(OPENVR_HEADER "${CMAKE_CURRENT_BINARY_DIR}/openvr_driver.h")
set(OPENVR_CLIENT_HEADER "${CMAKE_CURRENT_BINARY_DIR}/openvr.h")
set(OPENVR_CLIENT_LIB "${CMAKE_CURRENT_BINARY_DIR}/openvr_api.lib")
set(OPENVR_CLIENT_DLL "${CMAKE_CURRENT_BINARY_DIR}/openvr_api.dll")
file(DOWNLOAD
  "https://raw.githubusercontent.com/ValveSoftware/openvr/${OPENVR_COMMIT}/headers/openvr_driver.h"
  "${OPENVR_HEADER}"
  TLS_VERIFY ON
  STATUS OPENVR_DOWNLOAD_STATUS)
list(GET OPENVR_DOWNLOAD_STATUS 0 OPENVR_DOWNLOAD_CODE)
if(NOT OPENVR_DOWNLOAD_CODE EQUAL 0)
  message(FATAL_ERROR "Could not download pinned OpenVR driver header: ${OPENVR_DOWNLOAD_STATUS}")
endif()

file(DOWNLOAD
  "https://raw.githubusercontent.com/ValveSoftware/openvr/${OPENVR_COMMIT}/headers/openvr.h"
  "${OPENVR_CLIENT_HEADER}"
  TLS_VERIFY ON
  STATUS OPENVR_CLIENT_HEADER_STATUS)
list(GET OPENVR_CLIENT_HEADER_STATUS 0 OPENVR_CLIENT_HEADER_CODE)
if(NOT OPENVR_CLIENT_HEADER_CODE EQUAL 0)
  message(FATAL_ERROR "Could not download pinned OpenVR client header: ${OPENVR_CLIENT_HEADER_STATUS}")
endif()

file(DOWNLOAD
  "https://raw.githubusercontent.com/ValveSoftware/openvr/${OPENVR_COMMIT}/lib/win64/openvr_api.lib"
  "${OPENVR_CLIENT_LIB}"
  TLS_VERIFY ON
  STATUS OPENVR_CLIENT_LIB_STATUS)
list(GET OPENVR_CLIENT_LIB_STATUS 0 OPENVR_CLIENT_LIB_CODE)
if(NOT OPENVR_CLIENT_LIB_CODE EQUAL 0)
  message(FATAL_ERROR "Could not download pinned OpenVR client import library: ${OPENVR_CLIENT_LIB_STATUS}")
endif()

file(DOWNLOAD
  "https://raw.githubusercontent.com/ValveSoftware/openvr/${OPENVR_COMMIT}/bin/win64/openvr_api.dll"
  "${OPENVR_CLIENT_DLL}"
  TLS_VERIFY ON
  STATUS OPENVR_CLIENT_DLL_STATUS)
list(GET OPENVR_CLIENT_DLL_STATUS 0 OPENVR_CLIENT_DLL_CODE)
if(NOT OPENVR_CLIENT_DLL_CODE EQUAL 0)
  message(FATAL_ERROR "Could not download pinned OpenVR client runtime: ${OPENVR_CLIENT_DLL_STATUS}")
endif()

add_library(driver_stormvr SHARED src/stormvr_driver.cpp)
target_include_directories(driver_stormvr PRIVATE "${CMAKE_CURRENT_BINARY_DIR}")
target_compile_definitions(driver_stormvr PRIVATE WIN32_LEAN_AND_MEAN NOMINMAX)
target_link_libraries(driver_stormvr PRIVATE ws2_32)
set_target_properties(driver_stormvr PROPERTIES
  OUTPUT_NAME "driver_stormvr"
  RUNTIME_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/stormvr/bin/win64"
  LIBRARY_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/stormvr/bin/win64"
  RUNTIME_OUTPUT_DIRECTORY_RELEASE "${CMAKE_BINARY_DIR}/stormvr/bin/win64"
  LIBRARY_OUTPUT_DIRECTORY_RELEASE "${CMAKE_BINARY_DIR}/stormvr/bin/win64"
  RUNTIME_OUTPUT_DIRECTORY_DEBUG "${CMAKE_BINARY_DIR}/stormvr/bin/win64"
  LIBRARY_OUTPUT_DIRECTORY_DEBUG "${CMAKE_BINARY_DIR}/stormvr/bin/win64")

file(MAKE_DIRECTORY "${CMAKE_BINARY_DIR}/stormvr/resources/settings")
configure_file(resources/driver.vrdrivermanifest "${CMAKE_BINARY_DIR}/stormvr/driver.vrdrivermanifest" COPYONLY)
configure_file(resources/default.vrsettings "${CMAKE_BINARY_DIR}/stormvr/resources/settings/default.vrsettings" COPYONLY)

configure_file(Install-StormVR-OpenVRDriver.ps1 "${CMAKE_BINARY_DIR}/stormvr/Install-StormVR-OpenVRDriver.ps1" COPYONLY)
configure_file(Remove-StormVR-OpenVRDriver.ps1 "${CMAKE_BINARY_DIR}/stormvr/Remove-StormVR-OpenVRDriver.ps1" COPYONLY)

add_executable(StormVRCompositorBridge bridge/stormvr_compositor_bridge.cpp)
target_include_directories(StormVRCompositorBridge PRIVATE "${CMAKE_CURRENT_BINARY_DIR}")
target_compile_definitions(StormVRCompositorBridge PRIVATE WIN32_LEAN_AND_MEAN NOMINMAX)
target_link_libraries(StormVRCompositorBridge PRIVATE "${OPENVR_CLIENT_LIB}" d3d11 dxgi ws2_32)
set_target_properties(StormVRCompositorBridge PROPERTIES
  RUNTIME_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/stormvr/bridge"
  RUNTIME_OUTPUT_DIRECTORY_RELEASE "${CMAKE_BINARY_DIR}/stormvr/bridge"
  RUNTIME_OUTPUT_DIRECTORY_DEBUG "${CMAKE_BINARY_DIR}/stormvr/bridge")
add_custom_command(TARGET StormVRCompositorBridge POST_BUILD
  COMMAND ${CMAKE_COMMAND} -E copy_if_different "${OPENVR_CLIENT_DLL}" "${CMAKE_BINARY_DIR}/stormvr/bridge/openvr_api.dll")
