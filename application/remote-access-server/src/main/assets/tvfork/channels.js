// SPDX-License-Identifier: GPL-2.0-or-later
// Channels of the TV on the phone: shows them, finds them and opens them on the TV.
'use strict';

(() => {
    // Rows added at a time: there can be thousands of channels
    const ROWS = 60;
    const POLLING_DELAY = 5000;
    const LOADING_DELAY = 1000;
    // The current programmes change, even if the channels don't
    const PROGRAMS_DELAY = 5 * 60000;
    // The TV is asked to update its lists when the page is opened, then from time to time
    const UPDATE_DELAY = 60 * 60000;
    const TIMEOUT = 10000;
    const PROBLEM_DURATION = 7000;

    const texts = document.body.dataset;
    const element = id => document.getElementById(id);
    const nowLine = element('now');
    const search = element('search');
    const groupList = element('groups');
    const failed = element('failed');
    const list = element('channels');
    const message = element('message');
    const everywhere = element('everywhere');
    const problem = element('problem');

    let data = { version: null, loading: true, failed: [], groups: [], channels: [] };
    let loadedAt = 0;
    let updatedAt = 0;
    // The group stays selected when coming back from another page
    let group = history.state && history.state.group || 'all';
    let playing = null;
    let choices = 0;
    let found = [];
    let pollingTimer = 0;
    let problemTimer = 0;

    // Neither the case nor the accents matter
    const simplify = text => text.toLowerCase().normalize('NFD').replace(/[\u0300-\u036f]/g, '').replace(/\s+/g, ' ').trim();

    function add(parent, tag, className, text) {
        const child = document.createElement(tag);
        if (className) child.className = className;
        if (text !== undefined) child.textContent = text;
        parent.append(child);
        return child;
    }

    async function request(address, body) {
        const controller = new AbortController();
        const timer = setTimeout(() => controller.abort(), TIMEOUT);
        let response, answer;
        try {
            response = await fetch(address, { method: body ? 'POST' : 'GET', body, cache: 'no-store', signal: controller.signal });
            answer = await response.text();
        } catch (error) {
            throw new Error(texts.notAnswering);
        } finally {
            clearTimeout(timer);
        }
        if (response.status === 401) {
            // This device isn't accepted anymore: the TV is asked again
            location.replace('/connect?to=/iptv');
            await new Promise(() => {});
        }
        // The TV explains what is wrong with a text
        if (!response.ok) throw new Error(/^text\/plain/.test(response.headers.get('Content-Type')) && answer || texts.notAnswering);
        return answer && JSON.parse(answer);
    }

    function showProblem(text, duration) {
        clearTimeout(problemTimer);
        if (problem.textContent !== text) problem.textContent = text;
        problem.hidden = !text;
        if (duration) problemTimer = setTimeout(() => { problem.hidden = true; }, duration);
    }

    // --- Channels ---------------------------------------------------------------------------

    /** Channels of the selected group, with the same numbers as on the TV. The closest ones to the searched text come first */
    function selectChannels() {
        const query = simplify(search.value);
        const words = query.split(' ');
        const results = [[], [], [], []];
        const known = new Set();
        let number = 0;
        for (const channel of data.channels) {
            if (group === 'favorites') {
                if (!channel.favorite || known.has(channel.id)) continue;
                known.add(channel.id);
            } else if (group !== 'all' && data.groups[channel.group].key !== group) continue;
            number++;
            if (query === String(number)) results[0].push({ channel, number });
            else if (channel.search.startsWith(query)) results[1].push({ channel, number });
            else if (channel.search.includes(query)) results[2].push({ channel, number });
            else if (words.every(word => channel.search.includes(word))) results[3].push({ channel, number });
        }
        found = results.flat();
        list.style.setProperty('--digits', String(number).length);
    }

    function createRow({ channel, number }) {
        const row = document.createElement('li');
        const button = add(row, 'button');
        button.type = 'button';
        button.dataset.id = channel.id;
        button.dataset.index = number - 1;
        add(button, 'span', 'number', number);
        const logo = add(button, 'span', 'logo');
        const showInitial = () => { logo.textContent = (channel.name.match(/[\p{L}\p{N}]/u) || [''])[0].toUpperCase(); };
        if (channel.logo) {
            const image = add(logo, 'img');
            image.loading = 'lazy';
            image.alt = '';
            image.onerror = showInitial;
            image.src = '/iptv/logo?id=' + channel.id;
        } else showInitial();
        const text = add(button, 'span', 'text');
        add(text, 'span', 'name', channel.name);
        if (channel.program) {
            add(text, 'span', 'program', channel.program.title);
            const progress = add(text, 'progress');
            progress.max = channel.program.stop - channel.program.start;
            progress.value = Date.now() - channel.program.start;
            progress.setAttribute('aria-hidden', 'true');
        }
        if (channel.id === playing) button.setAttribute('aria-current', 'true');
        return row;
    }

    function addRows(count = ROWS) {
        const first = list.childElementCount;
        list.append(...found.slice(first, first + count).map(createRow));
        // Go on until the bottom of the screen is reached
        if (list.childElementCount < found.length) nextRows.observe(list.lastElementChild);
    }

    const nextRows = new IntersectionObserver(entries => {
        if (!entries.some(entry => entry.isIntersecting)) return;
        nextRows.disconnect();
        addRows();
    }, { rootMargin: '1000px' });

    function showChannels(count) {
        selectChannels();
        nextRows.disconnect();
        list.replaceChildren();
        addRows(count);
        const isEmpty = found.length === 0;
        if (!isEmpty) message.textContent = '';
        else if (data.channels.length > 0) message.textContent = texts.nothingFound;
        else message.textContent = data.loading ? texts.loading : '';
        everywhere.hidden = !isEmpty || group === 'all' || data.channels.length === 0;
    }

    function showGroups() {
        const groups = [];
        if (data.channels.some(channel => channel.favorite)) groups.push({ key: 'favorites', name: texts.favorites });
        if (data.groups.length > 1) groups.push(...data.groups);
        if (!groups.some(({ key }) => key === group)) group = 'all';
        if (groups.length > 0) groups.unshift({ key: 'all', name: texts.all });
        groupList.replaceChildren(...groups.map(({ key, name }) => {
            const button = document.createElement('button');
            button.type = 'button';
            button.dataset.key = key;
            button.textContent = name || texts.others;
            button.setAttribute('aria-pressed', key === group);
            return button;
        }));
    }

    function selectGroup(key) {
        group = key;
        history.replaceState({ group }, '');
        for (const button of groupList.children) {
            const isSelected = button.dataset.key === key;
            button.setAttribute('aria-pressed', isSelected);
            if (isSelected) button.scrollIntoView({ block: 'nearest', inline: 'center' });
        }
        showResults();
    }

    /** The results start at the top, whatever was seen before */
    function showResults() {
        showChannels();
        const top = document.querySelector('header').offsetHeight;
        if (window.scrollY > top) window.scrollTo(0, top);
    }

    function showPlaying(id) {
        playing = id;
        for (const button of list.querySelectorAll('button')) {
            if (button.dataset.id === id) button.setAttribute('aria-current', 'true');
            else button.removeAttribute('aria-current');
        }
        const channel = data.channels.find(channel => channel.id === id);
        const text = channel ? texts.now.replace('%s', () => channel.name) : '';
        if (nowLine.textContent !== text) nowLine.textContent = text;
    }

    // --- TV ---------------------------------------------------------------------------------

    async function readChannels() {
        const isOld = Date.now() - updatedAt > UPDATE_DELAY;
        const answer = await request('/iptv/channels' + (isOld ? '?update=1' : ''));
        if (isOld) updatedAt = Date.now();
        // Nothing to choose: add a list first
        if (answer.lists === 0) return location.replace('/iptv/lists');
        for (const channel of answer.channels) channel.search = simplify(channel.name);
        const isFirst = data.channels.length === 0;
        data = answer;
        loadedAt = Date.now();
        failed.hidden = data.failed.length === 0;
        failed.textContent = texts.failed.replace('%s', () => data.failed.join(', '));
        showGroups();
        // The rows already seen are still needed: the page must not jump
        showChannels(isFirst ? ROWS : Math.max(ROWS, list.childElementCount));
    }

    async function update() {
        clearTimeout(pollingTimer);
        if (document.hidden) return;
        const before = choices;
        try {
            const answer = await request('/iptv/now');
            if (answer.version !== data.version || Date.now() - loadedAt > PROGRAMS_DELAY) await readChannels();
            // A channel can have been chosen since the question
            if (before === choices) showPlaying(answer.playing);
            if (problem.dataset.isLasting) showProblem('');
            delete problem.dataset.isLasting;
        } catch (error) {
            problem.dataset.isLasting = true;
            showProblem(error.message);
            if (data.channels.length === 0) message.textContent = '';
        }
        clearTimeout(pollingTimer);
        pollingTimer = setTimeout(update, data.loading ? LOADING_DELAY : POLLING_DELAY);
    }

    async function play(id, index) {
        const before = playing;
        const choice = ++choices;
        showPlaying(id);
        try {
            await request('/iptv/play', new URLSearchParams({ id, index, group }));
        } catch (error) {
            if (choice !== choices) return;
            showPlaying(before);
            showProblem(error.message, PROBLEM_DURATION);
        }
    }

    list.addEventListener('click', event => {
        const button = event.target.closest('button');
        if (!button) return;
        search.blur();
        play(button.dataset.id, button.dataset.index);
    });
    groupList.addEventListener('click', event => {
        const button = event.target.closest('button');
        if (button) selectGroup(button.dataset.key);
    });
    everywhere.addEventListener('click', () => selectGroup('all'));
    search.addEventListener('input', showResults);
    // The keyboard hides half of the results
    element('filters').addEventListener('submit', event => {
        event.preventDefault();
        search.blur();
    });
    document.addEventListener('visibilitychange', update);
    window.addEventListener('pageshow', update);
})();
