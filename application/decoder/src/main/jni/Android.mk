# SPDX-License-Identifier: GPL-2.0-or-later
LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)
LOCAL_MODULE := tvcodec
LOCAL_SRC_FILES := decoder.c
LOCAL_CFLAGS := -std=c11 -O2 -Wall -Wextra -Werror -fvisibility=hidden
# The functions are found by their names, libmediandk is only here to be required
LOCAL_LDLIBS := -ldl -llog -lmediandk
# The devices with memory pages of 16 KB need it
LOCAL_LDFLAGS := -Wl,-z,max-page-size=16384
include $(BUILD_SHARED_LIBRARY)
