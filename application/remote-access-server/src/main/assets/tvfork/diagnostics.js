// SPDX-License-Identifier: GPL-2.0-or-later
// Copies the text of the diagnostics, or shares it with another application.
'use strict';

(() => {
    const report = document.getElementById('report');
    const copy = document.getElementById('copy');
    const share = document.getElementById('share');
    const copyLabel = copy.textContent;
    let timer = 0;

    async function copyReport() {
        try {
            await navigator.clipboard.writeText(report.value);
            return true;
        } catch (error) {
            // Refused by the browser: the text is at least selected
            report.focus();
            report.setSelectionRange(0, report.value.length);
            return document.execCommand('copy');
        }
    }

    copy.addEventListener('click', async () => {
        if (!await copyReport()) return;
        copy.textContent = copy.dataset.done;
        clearTimeout(timer);
        timer = setTimeout(() => { copy.textContent = copyLabel; }, 3000);
    });

    // A file isn't cut by the messengers, unlike a long text
    const files = [new File([report.value], 'player-diagnostics.txt', { type: 'text/plain' })];
    if (navigator.canShare && navigator.canShare({ files })) {
        share.hidden = false;
        // It's an error too when no application is chosen
        share.addEventListener('click', () => navigator.share({ files }).catch(() => {}));
    }
})();
