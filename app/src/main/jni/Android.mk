# Builds libhev-socks5-tunnel.so from the pinned git submodule.
# The submodule source is not vendored in this repository; fetch it with
# ./scripts/setup.sh (git submodule update --init --recursive).
LOCAL_PATH := $(call my-dir)
include $(LOCAL_PATH)/hev-socks5-tunnel/Android.mk
