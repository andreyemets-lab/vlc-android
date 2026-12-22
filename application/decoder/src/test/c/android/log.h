// SPDX-License-Identifier: GPL-2.0-or-later
// The part of the Android headers used by decoder.c, to test it on a computer
#pragma once

enum { ANDROID_LOG_INFO = 4 };
extern int logged_messages;
int __android_log_write(int priority, const char *tag, const char *message);
