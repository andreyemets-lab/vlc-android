// SPDX-License-Identifier: GPL-2.0-or-later
// Asks the TV to accept this device, then waits for the answer given with its remote.
'use strict';

(() => {
    const POLLING_DELAY = 1000;
    const TIMEOUT = 10000;
    const MAX_FAILURES = 5;

    const status = document.getElementById('status');
    const again = document.getElementById('again');
    const texts = status.dataset;

    const pause = delay => new Promise(done => setTimeout(done, delay));

    async function post(address, body) {
        const controller = new AbortController();
        const timer = setTimeout(() => controller.abort(), TIMEOUT);
        try {
            const response = await fetch(address, { method: 'POST', body, cache: 'no-store', signal: controller.signal });
            const isText = /^text\/plain/.test(response.headers.get('Content-Type'));
            return { status: response.status, isDone: response.ok, text: await response.text(), isText };
        } finally {
            clearTimeout(timer);
        }
    }

    function stop(text) {
        status.textContent = text;
        status.className = 'error';
        again.hidden = false;
    }

    /** The TV explains what is wrong with a text */
    const stopWith = answer => stop(answer.isText && answer.text || texts.notAnswering);

    async function ask() {
        again.hidden = true;
        status.className = '';
        status.textContent = texts.waiting;
        try {
            const asked = await post('/connect/ask');
            if (!asked.isDone) return stopWith(asked);
            for (let failures = 0; ;) {
                await pause(POLLING_DELAY);
                let answer;
                try {
                    answer = await post('/connect/answer', new URLSearchParams({ id: asked.text }));
                } catch (error) {
                    if (++failures === MAX_FAILURES) throw error;
                    continue;
                }
                failures = 0;
                if (answer.status === 202) continue;
                if (answer.isDone) return location.replace(texts.next);
                return stopWith(answer);
            }
        } catch (error) {
            stop(texts.notAnswering);
        }
    }

    again.addEventListener('click', ask);
    ask();
})();
