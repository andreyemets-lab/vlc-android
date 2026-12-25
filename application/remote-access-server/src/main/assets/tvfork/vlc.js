// SPDX-License-Identifier: GPL-2.0-or-later
// The page of VLC asks unknown devices for a code, which a TV doesn't show: the TV is asked to accept them instead.
'use strict';

setInterval(() => {
    if (location.hash.startsWith('#/login')) location.replace('/connect?to=/index.html');
}, 300);
