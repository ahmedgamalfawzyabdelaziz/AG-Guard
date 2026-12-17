APP_OPTIM := release
APP_PLATFORM := android-26
APP_ABI := armeabi-v7a arm64-v8a x86_64
APP_CFLAGS := -O3
# JNI contract: upstream defaults are PKGNAME=hev/htproxy CLSNAME=TProxyService,
# matching hev.htproxy.TProxyService in this app, so no override is needed.
# 16 KB page-size alignment for Android 15+ devices.
APP_LDFLAGS := -Wl,-z,max-page-size=16384
NDK_TOOLCHAIN_VERSION := clang
