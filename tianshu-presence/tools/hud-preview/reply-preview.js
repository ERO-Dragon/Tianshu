// The preview clock drives simulated chunks, reading time and fading together.
window.createReplyPreview = function (clock, bounds, motion) {
    'use strict';
    const byId = id => document.getElementById(id);
    const area = byId('reply-area');
    const enabled = byId('reply-enabled');
    const playerEnabled = byId('reply-player-enabled');
    const partnerEnabled = byId('reply-partner-enabled');
    const hud = byId('hud-enabled');
    const speaker = byId('reply-speaker');
    const input = byId('reply-body');
    const playerInput = byId('reply-player');
    const play = byId('reply-play');
    const languages = window.replyPreviewLanguages;
    const messages = [];
    let words;
    let holdMillis;
    let displayUnit = 1;
    let bubbleScale = 1;
    let fontScale = 1;
    let regionDrag;

    function scaleLayout() {
        area.style.fontSize = (11 * displayUnit * fontScale) + 'px';
        area.style.gap = (6 * displayUnit * bubbleScale) + 'px';
        area.style.setProperty('--bubble-padding', (6 * displayUnit * bubbleScale) + 'px');
        area.style.setProperty('--bubble-padding-x', (8 * displayUnit * bubbleScale) + 'px');
        area.style.setProperty('--bubble-gap', (3 * displayUnit * bubbleScale) + 'px');
        area.style.setProperty('--bubble-radius', (8 * displayUnit * bubbleScale) + 'px');
    }

    function fit() {
        const gap = parseFloat(getComputedStyle(area).rowGap);
        let remaining = area.getBoundingClientRect().height;
        for (let i = messages.length - 1; i >= 0; i--) {
            const {node, body} = messages[i];
            remaining -= node.getBoundingClientRect().height;
            node.style.visibility = remaining >= -0.001 ? '' : 'hidden';
            if (!node.style.visibility) body.scrollTop = body.scrollHeight;
            remaining -= gap;
        }
    }

    for (const [key, [min, max, initial]] of Object.entries(bounds)) {
        if (key === 'right' || key === 'bottom') continue;
        const label = document.createElement('label');
        label.className = 'slider';
        const name = document.createElement('span');
        name.dataset.replyLabel = key;
        const output = document.createElement('output');
        const range = document.createElement('input');
        Object.assign(range, {type: 'range', id: 'reply-' + key, min, max, value: initial});
        function apply() {
            const value = range.valueAsNumber;
            output.value = value + (key === 'hold' ? ' s' : '%');
            if (key === 'hold') holdMillis = value * 1000;
            else if (key === 'size') bubbleScale = value / 100;
            else if (key === 'font') fontScale = value / 100;
            else area.style.setProperty('--' + key, value + '%');
            scaleLayout();
            fit();
        }
        label.append(name, ' ', output, range);
        byId('reply-sliders').append(label);
        range.addEventListener('input', apply);
        apply();
    }

    function language(locale) {
        const index = Math.max(0, speaker.selectedIndex);
        const useSample = !words || input.value === words.samples[index];
        const usePlayerSample = !words || playerInput.value === words.playerSample;
        words = languages[locale];
        document.querySelectorAll('[data-reply-label]').forEach(node => {
            node.textContent = words[node.dataset.replyLabel];
        });
        speaker.replaceChildren(...words.speakers.map((name, i) => new Option(name, i)));
        speaker.selectedIndex = index;
        if (useSample) input.value = words.samples[index];
        if (usePlayerSample) playerInput.value = words.playerSample;
        sync();
    }

    function makeBubble(name, speakerId, value, streaming, started) {
        const node = document.createElement('div');
        node.className = 'reply-bubble' + (streaming ? ' streaming' : '');
        node.dataset.speaker = speakerId;
        const author = document.createElement('div');
        author.className = 'reply-speaker';
        const label = document.createElement('span');
        label.textContent = name;
        author.append(label);
        const body = document.createElement('div');
        body.className = 'reply-content';
        const text = document.createTextNode('');
        body.append(text);
        node.append(author, body);
        area.prepend(node);
        const units = Array.from(value);
        const completed = streaming ? started + Math.max(0, units.length - 1) * 42 : started;
        const item = {node, body, text, units, started, shown: 0, completed};
        messages.push(item);
        if (!streaming) {
            text.appendData(value);
            item.shown = units.length;
        }
    }

    function sync() {
        play.disabled = !hud.checked || !enabled.checked
            || (!playerEnabled.checked && !partnerEnabled.checked)
            || (playerEnabled.checked && !playerInput.value.trim())
            || (partnerEnabled.checked && !input.value.trim());
        if (!hud.checked || !enabled.checked) {
            messages.length = 0;
            area.replaceChildren();
        }
    }

    function start() {
        sync();
        if (play.disabled) return;
        const started = clock();
        if (playerEnabled.checked) {
            makeBubble(words.playerName, 'player', playerInput.value.trim(), false, started);
        }
        if (partnerEnabled.checked) {
            makeBubble(words.speakers[speaker.selectedIndex], speaker.value, input.value.trim(), true, started);
        }
        tick(started);
        fit();
    }

    function tick(now) {
        let changed = false;
        for (let i = messages.length - 1; i >= 0; i--) {
            const item = messages[i];
            const fade = (now - item.completed - holdMillis) / motion.fadeMs;
            if (fade >= 1) {
                item.node.remove();
                messages.splice(i, 1);
                changed = true;
                continue;
            }
            const count = Math.min(item.units.length, 1 + Math.floor((now - item.started) / 42));
            if (count > item.shown) {
                item.text.appendData(item.units.slice(item.shown, count).join(''));
                item.shown = count;
                changed = true;
            }
            const remaining = 1 - Math.min(1, Math.max(0, (now - item.started) / motion.enterMs));
            const slide = remaining ** 3;
            const style = item.node.style;
            if (slide > 0 || fade > 0 || style.opacity) {
                style.opacity = slide > 0 || fade > 0 ? String((1 - slide) * (1 - Math.max(0, fade))) : '';
            }
            if (slide > 0 || style.transform) {
                const offset = (slide * 6 * displayUnit * bubbleScale) + 'px';
                style.transform = slide > 0 ? 'translateY(' + offset + ')' : '';
                style.clipPath = slide > 0 ? 'inset(0 0 ' + offset + ' 0 round var(--bubble-radius) var(--bubble-radius) 0 var(--bubble-radius))' : '';
            }
        }
        if (changed) fit();
    }

    area.style.setProperty('--right', bounds.right[2] + '%');
    area.style.setProperty('--bottom', bounds.bottom[2] + '%');
    area.addEventListener('pointerdown', event => {
        const rect = area.getBoundingClientRect();
        const reach = 9;
        const horizontal = event.clientX - rect.left < reach ? -1 : rect.right - event.clientX < reach ? 1 : 0;
        const vertical = event.clientY - rect.top < reach ? -1 : rect.bottom - event.clientY < reach ? 1 : 0;
        regionDrag = {x: event.clientX, y: event.clientY, rect, horizontal, vertical};
        area.setPointerCapture(event.pointerId);
        event.preventDefault();
    });
    area.addEventListener('pointermove', event => {
        if (!regionDrag) return;
        const drag = regionDrag;
        const parent = area.parentElement.getBoundingClientRect();
        const dx = event.clientX - drag.x;
        const dy = event.clientY - drag.y;
        let left = drag.rect.left - parent.left + (drag.horizontal ? (drag.horizontal < 0 ? dx : 0) : dx);
        let top = drag.rect.top - parent.top + (drag.vertical ? (drag.vertical < 0 ? dy : 0) : dy);
        let width = drag.rect.width + drag.horizontal * dx;
        let height = drag.rect.height + drag.vertical * dy;
        if (!drag.horizontal) width = drag.rect.width;
        if (!drag.vertical) height = drag.rect.height;
        width = clamp(width, parent.width * bounds.width[0] / 100, parent.width * bounds.width[1] / 100);
        height = clamp(height, parent.height * bounds.height[0] / 100, parent.height * bounds.height[1] / 100);
        left = clamp(left, 0, parent.width - width);
        top = clamp(top, 0, parent.height - height);
        const right = (left + width) / parent.width * 100;
        const bottom = (top + height) / parent.height * 100;
        area.style.setProperty('--width', width / parent.width * 100 + '%');
        area.style.setProperty('--height', height / parent.height * 100 + '%');
        area.style.setProperty('--right', right + '%');
        area.style.setProperty('--bottom', bottom + '%');
        fit();
    });
    area.addEventListener('pointerup', () => { regionDrag = null; });

    enabled.addEventListener('change', sync);
    hud.addEventListener('change', sync);
    input.addEventListener('input', sync);
    playerInput.addEventListener('input', sync);
    playerEnabled.addEventListener('change', sync);
    partnerEnabled.addEventListener('change', sync);
    speaker.addEventListener('change', () => {
        input.value = words.samples[speaker.selectedIndex];
        sync();
    });
    play.addEventListener('click', start);
    let logicalWidth = 960;
    function resize() {
        displayUnit = area.parentElement.clientWidth / logicalWidth;
        scaleLayout();
        fit();
    }
    new ResizeObserver(resize).observe(area.parentElement);
    return {language, start, tick, resize(width) {
        logicalWidth = Math.max(1, width);
        resize();
    }};
};
