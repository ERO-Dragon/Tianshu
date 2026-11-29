/*
 * Drives the presence HUD preview: the control panel, the virtual clocks, the visual transition and loading
 * handoff, and the partner marker's lease. The drawing itself lives in renderer.js; this file only decides
 * what state a frame is in.
 */
(function () {
    'use strict';

    const $ = (id) => document.getElementById(id);
    const clamp = (value, low, high) => Math.min(high, Math.max(low, value));
    const clamp01 = (value) => clamp(value, 0, 1);
    const smootherstep = (value) => value * value * value * (value * (value * 6 - 15) + 10);

    const modelElement = $('presence-hud-model');
    let model = null;
    try {
        model = JSON.parse(modelElement.textContent);
    } catch (failure) {
        $('asset-status').textContent = '模型为空：先运行 exportHudPreviewAssets';
        $('asset-status').classList.add('bad');
        throw failure;
    }

    const constant = (owner, name) => {
        const value = model.constants[owner] ? model.constants[owner][name] : undefined;
        if (value === undefined) {
            throw new Error('model is missing ' + owner + '.' + name);
        }
        return value;
    };

    const DEFAULT_SIZE = constant('PresenceHudSettings', 'DEFAULT_ICON_SIZE_PIXELS');
    const MIN_SIZE = constant('PresenceHudSettings', 'MIN_ICON_SIZE_PIXELS');
    const MAX_SIZE = constant('PresenceHudSettings', 'MAX_ICON_SIZE_PIXELS');
    const DEFAULT_X = constant('PresenceHudLayout', 'DEFAULT_X');
    const XP_TOP_OFFSET = constant('PresenceHudLayout', 'EXPERIENCE_LEVEL_TOP_OFFSET');
    const XP_GAP = constant('PresenceHudLayout', 'EXPERIENCE_LEVEL_GAP');
    const TRANSITION_MILLIS = constant('PresenceIconElementController', 'TRANSITION_MILLIS');
    const ENTER_MILLIS = constant('PresencePartnerIconRenderer', 'ENTER_MILLIS');
    const EXIT_MILLIS = constant('PresencePartnerIconRenderer', 'EXIT_MILLIS');
    const ENTER_MIN_SCALE = constant('PresencePartnerIconRenderer', 'ENTER_MIN_SCALE');
    const ENTER_SPIN = constant('PresencePartnerIconRenderer', 'ENTER_SPIN_RADIANS');
    const EXIT_MIN_SCALE = constant('PresencePartnerIconRenderer', 'EXIT_MIN_SCALE');
    const CROSSFADE_MILLIS = constant('PresencePartnerIconRenderer', 'CROSSFADE_MILLIS');
    const LEASE_GRACE_MILLIS = constant('PresencePartnerStore', 'LEASE_GRACE_MILLIS');
    const EXIT_SPIN = constant('PresencePartnerIconRenderer', 'EXIT_SPIN_RADIANS');
    const RING_GROW_MILLIS = constant('PresencePartnerIconRenderer', 'RING_GROW_MILLIS');

    const SCREENS = {
        '1920x1080@2': { physicalW: 1920, physicalH: 1080, scale: 2 },
        '1920x1080@3': { physicalW: 1920, physicalH: 1080, scale: 3 },
        '2560x1440@2': { physicalW: 2560, physicalH: 1440, scale: 2 },
        '2560x1440@3': { physicalW: 2560, physicalH: 1440, scale: 3 },
        '1280x720@2': { physicalW: 1280, physicalH: 720, scale: 2 },
        '3840x2160@3': { physicalW: 3840, physicalH: 2160, scale: 3 }
    };

    const PRIMARY_CYCLE = ['IDLE', 'LISTENING', 'LOADING', 'THINKING', 'RESPONDING', 'ERROR', 'RECONNECTING'];

    // Order of ShapeWeights in the prototype program. Loading uses the Morph envelope.
    const SHAPES = ['IDLE', 'LISTENING', 'THINKING', 'RESPONDING', 'ERROR', 'RECONNECTING'];
    const LOADING_TRANSITION_MILLIS = constant('PresenceIconElementController', 'LOADING_TRANSITION_MILLIS');

    const state = {
        primary: 'THINKING',
        backgroundTask: false,
        preset: 'PRESET_FOUR',
        hud: true,
        icon: true,
        text: true,
        shader: true,
        partnerEnabled: false,
        partnerPinned: false,
        size: DEFAULT_SIZE,
        posX: DEFAULT_X,
        posY: -1,
        defaultAnchor: true,
        language: 'zh_cn',
        screen: '1920x1080@2',
        partnerIcon: 'star',
        leaseSeconds: 8,
        autoCycle: false,
        paused: false,
        speed: 1,
        zoom: 1
    };

    let renderMs = 0;
    let wallMs = 0;
    let lastFrameTime = 0;
    let autoCycleAt = 0;
    let autoCycleIndex = 0;

    const transition = { from: null, target: null, startedAt: 0, duration: TRANSITION_MILLIS };
    const partner = {
        shown: null,
        fading: null,
        shownSince: 0,
        fadingSince: 0,
        entering: false,
        hiddenSince: null,
        ringGrowFrom: 0,
        ringGrowAt: null,
        lastLeaseUntil: null,
        ringDrawn: 0
    };
    let leaseUntil = 0;
    let partnerSplit = 0;
    const badge = model.constants.PresenceIconElementRenderer;

    let screen = resolveScreen();

    function resolveScreen() {
        const preset = SCREENS[state.screen];
        return {
            physicalW: preset.physicalW,
            physicalH: preset.physicalH,
            scale: preset.scale,
            logicalW: Math.ceil(preset.physicalW / preset.scale),
            logicalH: Math.ceil(preset.physicalH / preset.scale)
        };
    }

    const renderer = window.PresenceHudRenderer.create(
        $('fallback-canvas'),
        $('shader-canvas'),
        $('overlay-canvas'),
        model
    );

    function visualState() {
        return model.visualStateOf[state.primary] || 'IDLE';
    }

    function paramsFor(visual, primary = state.primary) {
        const values = model.visualParameters[visual];
        return {
            state: primary,
            weights: SHAPES.map(shape => Number(shape === (primary === 'LOADING' ? 'IDLE' : primary))),
            intensity: values.intensity,
            speed: values.speed,
            convergence: values.convergence,
            pulse: values.pulse,
            loadingBlend: Number(primary === 'LOADING')
        };
    }

    function currentParams() {
        return paramsFor(visualState());
    }

    function transitionMillisFor(from, to) {
        const loading = from.state === 'LOADING' || to.state === 'LOADING';
        return loading ? LOADING_TRANSITION_MILLIS : TRANSITION_MILLIS;
    }

    function sampleParams(now) {
        if (!transition.target) {
            return currentParams();
        }
        const from = transition.from || transition.target;
        const to = transition.target;
        const progress = clamp01((now - transition.startedAt) / (transition.duration || TRANSITION_MILLIS));
        if (from === to || progress >= 1) {
            return to;
        }
        const eased = smootherstep(progress);
        return {
            state: to.state,
            weights: to.weights && to.weights.map((weight, i) => from.weights[i] + (weight - from.weights[i]) * eased),
            intensity: from.intensity + (to.intensity - from.intensity) * eased,
            speed: from.speed + (to.speed - from.speed) * eased,
            convergence: from.convergence + (to.convergence - from.convergence) * eased,
            pulse: from.pulse + (to.pulse - from.pulse) * eased,
            loadingBlend: from.loadingBlend + (to.loadingBlend - from.loadingBlend) * eased
        };
    }

    function beginTransition(now) {
        const target = currentParams();
        const from = sampleParams(now);
        if (target.weights && target.state === 'LOADING') target.weights = from.weights;
        transition.from = from;
        transition.target = target;
        transition.duration = transitionMillisFor(from, target);
        transition.startedAt = now;
    }

    function resolveLayout() {
        const width = Math.max(1, screen.logicalW);
        const height = Math.max(1, screen.logicalH);
        const size = finiteClamp(state.size, MIN_SIZE, MAX_SIZE, DEFAULT_SIZE);
        const x = clamp01(state.posX);
        const defaultAnchor = state.defaultAnchor;
        const y = defaultAnchor ? 0 : clamp01(state.posY);
        const centreX = clamp(x * width, size / 2, width - size / 2);
        const centreY = defaultAnchor
            ? height - XP_TOP_OFFSET - XP_GAP - size / 2
            : clamp(y * height, size / 2, height - size / 2);
        return {
            centerX: centreX,
            centerY: centreY,
            sizePixels: size,
            defaultAnchor: defaultAnchor,
            normalizedX: x,
            normalizedY: y
        };
    }

    function finiteClamp(value, low, high, fallback) {
        if (!Number.isFinite(value)) {
            return fallback;
        }
        return Math.min(high, Math.max(low, value));
    }

    function textKey() {
        return model.textKeyPrefix + state.primary.toLowerCase();
    }

    function displayText() {
        const language = model.texts[state.language] || {};
        return language[state.primary.toLowerCase()] || '';
    }

    function remainingFor(marker, now) {
        return marker ? clamp01((marker.leaseUntil - now) / marker.duration) : 0;
    }

    function startRing(from, renderTime) {
        partner.ringDrawn = from;
        partner.ringGrowFrom = from;
        partner.ringGrowAt = renderTime;
    }

    function partnerFrame(now, wall) {
        const markers = [];
        const remaining = state.partnerEnabled ? clamp01((leaseUntil - wall) / (state.leaseSeconds * 1000)) : 0;
        let coverage = 0;
        const visible = state.partnerEnabled && (state.partnerPinned || wall <= leaseUntil + LEASE_GRACE_MILLIS);
        if (visible) {
            const next = { iconId: state.partnerIcon, leaseUntil, duration: state.leaseSeconds * 1000 };
            const changedMarker = !partner.shown || partner.shown.iconId !== next.iconId;
            if (remaining <= 0) {
                partner.ringGrowAt = null;
            } else if (partner.lastLeaseUntil !== next.leaseUntil) {
                if (wall - (next.leaseUntil - next.duration) < RING_GROW_MILLIS) {
                    startRing(remainingFor(partner.shown, wall) > 0 ? partner.ringDrawn : 0, now);
                } else {
                    partner.ringGrowAt = null;
                }
                partner.lastLeaseUntil = next.leaseUntil;
            } else if (changedMarker) {
                partner.ringGrowAt = null;
            }
            if (!partner.shown) {
                partner.entering = true;
                partner.shownSince = now;
            } else if (changedMarker) {
                const outgoing = partner.hiddenSince !== null
                    ? 1 - clamp01((now - partner.hiddenSince) / EXIT_MILLIS)
                    : partner.entering ? clamp01((now - partner.shownSince) / ENTER_MILLIS) : 1;
                partner.fading = partner.shown;
                partner.fadingSince = now - (1 - outgoing) * CROSSFADE_MILLIS;
                partner.entering = false;
                partner.shownSince = now;
            }
            partner.hiddenSince = null;
            partner.shown = next;
            if (remaining <= 0 || (partner.ringGrowAt !== null && now - partner.ringGrowAt >= RING_GROW_MILLIS)) {
                partner.ringGrowAt = null;
            }
            coverage = partner.ringGrowAt === null ? remaining : partner.ringGrowFrom
                + (remaining - partner.ringGrowFrom) * clamp01((now - partner.ringGrowAt) / RING_GROW_MILLIS);
            partner.ringDrawn = coverage;
            const enter = partner.entering ? clamp01((now - partner.shownSince) / ENTER_MILLIS) : 1;
            markers.push({ iconId: next.iconId, ringCoverage: coverage,
                alpha: partner.entering ? enter : clamp01((now - partner.shownSince) / CROSSFADE_MILLIS),
                scale: ENTER_MIN_SCALE + (1 - ENTER_MIN_SCALE) * enter, spin: ENTER_SPIN * (1 - enter) });
            if (enter >= 1) partner.entering = false;
        } else if (partner.shown) {
            partner.hiddenSince ??= now;
            const leaving = clamp01((now - partner.hiddenSince) / EXIT_MILLIS);
            if (leaving < 1) {
                coverage = remainingFor(partner.shown, wall);
                markers.push({ iconId: partner.shown.iconId, ringCoverage: coverage, alpha: 1 - leaving,
                    scale: 1 - (1 - EXIT_MIN_SCALE) * leaving, spin: EXIT_SPIN * leaving });
            } else {
                partner.shown = null;
                partner.fading = null;
            }
        }
        if (partner.fading) {
            let alpha = 1 - clamp01((now - partner.fadingSince) / CROSSFADE_MILLIS);
            if (partner.hiddenSince !== null) alpha = Math.min(alpha, 1 - clamp01((now - partner.hiddenSince) / EXIT_MILLIS));
            if (alpha > 0.01) {
                markers.push({ iconId: partner.fading.iconId, ringCoverage: remainingFor(partner.fading, wall),
                    alpha, scale: 1, spin: 0 });
            } else {
                partner.fading = null;
            }
        }
        return { markers, visible, ringCoverage: coverage, remaining };
    }

    function restartLease(now) {
        leaseUntil = now + state.leaseSeconds * 1000;
    }

    function setPrimary(primary) {
        if (state.primary === primary) {
            return;
        }
        const now = renderMs;
        state.primary = primary;
        beginTransition(now);
        syncPrimaryButtons();
    }

    function syncPrimaryButtons() {
        document.querySelectorAll('.state-button').forEach((button) => {
            button.classList.toggle('active', button.dataset.primary === state.primary);
        });
    }

    let iconWasVisible = false;

    function frame(now) {
        const delta = Math.min(100, lastFrameTime === 0 ? 16 : now - lastFrameTime);
        lastFrameTime = now;
        const scaled = state.paused ? 0 : delta * state.speed;
        if (!state.paused) {
            renderMs += scaled;
            wallMs += scaled;
        }

        if (state.autoCycle && renderMs - autoCycleAt > 2000) {
            autoCycleAt = renderMs;
            autoCycleIndex = (autoCycleIndex + 1) % PRIMARY_CYCLE.length;
            setPrimary(PRIMARY_CYCLE[autoCycleIndex]);
        }

        const iconVisible = state.hud && state.icon;
        if (iconVisible && !iconWasVisible) {
            transition.target = currentParams();
            transition.from = transition.target;
        }
        const firstVisibleFrame = iconVisible && !iconWasVisible;
        iconWasVisible = iconVisible;
        const visual = sampleParams(renderMs);
        const layout = resolveLayout();
        const display = {
            text: displayText(),
            backgroundTask: state.backgroundTask,
            primaryState: state.primary
        };
        const partnerAllowed = iconVisible && model.partnerStates.includes(state.primary);
        if (!partnerAllowed) {
            partner.shown = null;
            partner.fading = null;
            partner.hiddenSince = null;
            partnerSplit = 0;
        }
        const currentPartner = partnerAllowed ? partnerFrame(renderMs, wallMs)
            : { markers: [], visible: false, ringCoverage: 0, remaining: 0 };
        if (firstVisibleFrame) partnerSplit = Number(currentPartner.visible);
        else if (currentPartner.visible) partnerSplit = Math.min(1, partnerSplit + scaled / ENTER_MILLIS);
        else partnerSplit = Math.max(0, partnerSplit - scaled / EXIT_MILLIS);

        // Pin the identity to the left shoulder. The background-task indicator uses the opposite side.
        const presence = smootherstep(partnerSplit);
        const size = layout.sizePixels;
        const shaderLayout = { ...layout, sizePixels: size * (1 - badge.BADGE_SHRINK * presence),
            centerX: layout.centerX + size * badge.BADGE_SHIFT_X * presence,
            centerY: layout.centerY + size * badge.BADGE_SHIFT_Y * presence };
        const markerLayout = { ...layout, sizePixels: size * badge.BADGE_SIZE,
            centerX: layout.centerX - size * badge.BADGE_X,
            centerY: layout.centerY - size * (state.preset === 'PRESET_FIVE' ? badge.WAVE_BADGE_Y : badge.BADGE_Y) };

        const frameData = {
            renderSeconds: renderMs / 1000,
            wallMillis: wallMs,
            logicalW: screen.logicalW,
            logicalH: screen.logicalH,
            scale: screen.scale,
            settings: {
                hudEnabled: state.hud,
                iconEnabled: state.icon,
                textEnabled: state.text,
                shaderEnabled: state.shader,
                preset: state.preset
            },
            layout, shaderLayout, markerLayout,
            visual: visual,
            display: display,
            partner: currentPartner
        };

        renderer.draw(frameData);
        updateReadout(frameData, now);
        requestAnimationFrame(frame);
    }

    let lastReadout = -1000;

    function updateReadout(frameData, now) {
        if (now - lastReadout < 90) {
            return;
        }
        lastReadout = now;
        const rows = [
            ['主状态', state.primary],
            ['视觉状态', frameData.visual.state],
            ['后台任务', state.backgroundTask ? '是' : '否'],
            ['文字键', textKey().replace(model.textKeyPrefix, '…')],
            ['文字', frameData.display.text || '（空 → 面板隐藏）'],
            ['尺寸', frameData.layout.sizePixels.toFixed(1) + ' px'],
            ['中心', frameData.layout.centerX.toFixed(0) + ', ' + frameData.layout.centerY.toFixed(0)],
            ['着色器尺寸', frameData.shaderLayout.sizePixels.toFixed(1) + ' px'],
            ['锚点', frameData.layout.defaultAnchor ? '经验条上方' : '自定义'],
            ['intensity', frameData.visual.intensity.toFixed(3)],
            ['speed', frameData.visual.speed.toFixed(3)],
            ['convergence', frameData.visual.convergence.toFixed(3)],
            ['pulse', frameData.visual.pulse.toFixed(3)],
            ['loadingBlend', frameData.visual.loadingBlend.toFixed(3)],
            ['过渡', transitionProgress().toFixed(2)],
            ['伙伴环', (frameData.partner.ringCoverage * 100).toFixed(0) + '% · 剩余 ' + (frameData.partner.remaining * 100).toFixed(0) + '%'],
            ['渲染时钟', (frameData.renderSeconds).toFixed(2) + ' s']
        ];
        const readout = $('readout');
        readout.textContent = '';
        rows.forEach(([label, value]) => {
            const term = document.createElement('dt');
            term.textContent = label;
            const definition = document.createElement('dd');
            definition.textContent = value;
            readout.append(term, definition);
        });

        const status = renderer.shaderStatus(model.texts[state.language].styles);
        const statusElement = $('shader-status');
        statusElement.textContent = status.text;
        statusElement.classList.toggle('bad', !status.ok);
    }

    function transitionProgress() {
        if (transition.from === transition.target) {
            return 1;
        }
        return clamp01((renderMs - transition.startedAt) / (transition.duration || TRANSITION_MILLIS));
    }

    // ------------------------------------------------------------------ controls

    document.querySelectorAll('.state-button').forEach((button) => {
        button.addEventListener('click', () => setPrimary(button.dataset.primary));
    });

    $('background-task').addEventListener('change', (event) => {
        state.backgroundTask = event.target.checked;
    });

    document.querySelectorAll('input[name="preset"]').forEach((input) => {
        input.addEventListener('change', () => {
            if (input.checked) {
                state.preset = input.value;
                transition.target = currentParams();
                transition.from = transition.target;
            }
        });
    });

    const toggles = {
        'hud-enabled': 'hud',
        'icon-enabled': 'icon',
        'text-enabled': 'text',
        'shader-enabled': 'shader'
    };
    Object.entries(toggles).forEach(([id, key]) => {
        $(id).addEventListener('change', (event) => {
            state[key] = event.target.checked;
        });
    });

    $('partner-enabled').addEventListener('change', (event) => {
        state.partnerEnabled = event.target.checked;
        if (state.partnerEnabled) restartLease(wallMs);
    });

    $('size').addEventListener('input', (event) => {
        state.size = Number(event.target.value);
        $('size-value').textContent = String(state.size);
        applyZoom();
    });

    $('pos-x').addEventListener('input', (event) => {
        state.posX = Number(event.target.value);
        $('pos-x-value').textContent = state.posX.toFixed(3);
        applyZoom();
    });

    $('default-anchor').addEventListener('change', (event) => {
        state.defaultAnchor = event.target.checked;
        state.posY = state.defaultAnchor ? -1 : Number($('pos-y').value);
        $('pos-y').disabled = state.defaultAnchor;
        $('pos-y-value').textContent = state.defaultAnchor ? '-1.000' : state.posY.toFixed(3);
        applyZoom();
    });

    $('pos-y').addEventListener('input', (event) => {
        state.posY = Number(event.target.value);
        $('pos-y-value').textContent = state.posY.toFixed(3);
        applyZoom();
    });

    $('partner-pinned').addEventListener('change', event => { state.partnerPinned = event.target.checked; });

    $('partner-icon').addEventListener('change', (event) => {
        state.partnerIcon = event.target.value;
    });

    $('lease').addEventListener('input', (event) => {
        state.leaseSeconds = Number(event.target.value);
        $('lease-value').textContent = state.leaseSeconds.toFixed(1);
        restartLease(wallMs);
    });

    $('restart-lease').addEventListener('click', () => restartLease(wallMs));

    $('auto-cycle').addEventListener('change', (event) => {
        state.autoCycle = event.target.checked;
        autoCycleAt = renderMs;
        autoCycleIndex = Math.max(0, PRIMARY_CYCLE.indexOf(state.primary));
    });

    $('replay-transition').addEventListener('click', () => {
        const now = renderMs;
        transition.from = paramsFor('IDLE', 'IDLE');
        transition.target = currentParams();
        transition.duration = transitionMillisFor(transition.from, transition.target);
        transition.startedAt = now;
    });

    $('language').addEventListener('change', (event) => {
        state.language = event.target.value;
        syncStyleNames();
    });

    $('screen').addEventListener('change', (event) => {
        state.screen = event.target.value;
        screen = resolveScreen();
        applyScreen();
    });

    $('zoom').addEventListener('change', (event) => {
        state.zoom = Number(event.target.value);
        applyZoom();
    });

    $('pause').addEventListener('click', () => {
        state.paused = !state.paused;
        $('pause').textContent = state.paused ? '继续' : '暂停';
    });

    $('speed').addEventListener('input', (event) => {
        state.speed = Number(event.target.value);
        $('speed-value').textContent = state.speed.toFixed(2) + '×';
    });

    $('copy-state').addEventListener('click', async () => {
        const layout = resolveLayout();
        const visual = sampleParams(renderMs);
        const payload = {
            primary: state.primary,
            visualState: visual.state,
            backgroundTask: state.backgroundTask,
            preset: state.preset,
            layout: {
                centerX: layout.centerX,
                centerY: layout.centerY,
                sizePixels: layout.sizePixels,
                defaultAnchor: layout.defaultAnchor
            },
            visual: {
                intensity: visual.intensity,
                speed: visual.speed,
                convergence: visual.convergence,
                pulse: visual.pulse,
                ...(visual.weights && { shapeWeights: Object.fromEntries(SHAPES.map((shape, i) => [shape, visual.weights[i]])) }),
                loadingBlend: visual.loadingBlend
            },
            text: displayText(),
            textKey: textKey()
        };
        try {
            await navigator.clipboard.writeText(JSON.stringify(payload, null, 2));
            $('asset-status').textContent = '状态已复制';
        } catch (failure) {
            $('asset-status').textContent = '剪贴板不可用（file:// 限制）';
        }
        $('asset-status').classList.remove('bad');
    });

    function applyScreen() {
        renderer.resize(screen);
        $('screen-label').textContent = screen.physicalW + '×' + screen.physicalH + ' · GUI ' + screen.scale + '× · 逻辑 '
            + screen.logicalW + '×' + screen.logicalH;
        applyZoom();
    }

    function applyZoom() {
        const surface = document.getElementById('screen-surface');
        const layout = resolveLayout();
        surface.style.transformOrigin = ((layout.centerX / Math.max(1, screen.logicalW)) * 100) + '% '
            + ((layout.centerY / Math.max(1, screen.logicalH)) * 100) + '%';
        surface.style.transform = state.zoom === 1 ? 'none' : 'scale(' + state.zoom + ')';
    }

    /** Optional deep link, mainly so a specific state can be screenshotted without clicking the panel. */
    function applyQuery() {
        const query = new URLSearchParams(window.location.search);
        const text = (name) => query.get(name);
        const flag = (name) => text(name) === '1' || text(name) === 'true';
        const number = (name, fallback) => {
            const raw = text(name);
            if (raw === null || raw === '') {
                return fallback;
            }
            const value = Number(raw);
            return Number.isFinite(value) ? value : fallback;
        };
        if (PRIMARY_CYCLE.includes(text('primary'))) {
            state.primary = text('primary');
        }
        if (text('preset') === 'PRESET_TWO') state.preset = 'PRESET_FIVE';
        if (Array.from(document.querySelectorAll('input[name="preset"]')).some(input => input.value === text('preset'))) {
            state.preset = text('preset');
        }
        if (flag('listening') && !text('primary')) {
            state.primary = 'LISTENING';
        }
        state.backgroundTask = flag('background');
        if (text('lang') && model.texts[text('lang')]) {
            state.language = text('lang');
        }
        if (SCREENS[text('screen')]) {
            state.screen = text('screen');
            screen = resolveScreen();
        }
        state.size = clamp(number('size', state.size), MIN_SIZE, MAX_SIZE);
        state.posX = clamp(number('posx', state.posX), 0, 1);
        state.defaultAnchor = !text('anchor') || flag('anchor');
        state.posY = state.defaultAnchor ? -1 : clamp(number('posy', 0.5), 0, 1);
        state.hud = !text('hud') || flag('hud');
        state.icon = !text('icon') || flag('icon');
        state.text = !text('text') || flag('text');
        state.shader = !text('shader') || flag('shader');
        state.partnerEnabled = flag('partner');
        state.partnerPinned = flag('pinned');
        state.partnerIcon = text('partnericon') || state.partnerIcon;
        state.leaseSeconds = clamp(number('lease', state.leaseSeconds), 2, 20);
        state.zoom = clamp(number('zoom', 1), 1, 3);
        state.speed = clamp(number('speed', 1), 0.1, 2);
        state.paused = flag('paused');
        state.autoCycle = flag('cycle');
        const at = number('t', 0);
        if (at > 0) {
            renderMs = at * 1000;
            wallMs = renderMs;
            autoCycleAt = renderMs;
        }
    }

    function syncStyleNames() {
        const names = model.texts[state.language].styles;
        document.querySelectorAll('input[name="preset"]').forEach(input => {
            input.nextElementSibling.textContent = names[input.value];
        });
    }

    function syncControls() {
        syncPrimaryButtons();
        syncStyleNames();
        $('background-task').checked = state.backgroundTask;
        document.querySelectorAll('input[name="preset"]').forEach((input) => {
            input.checked = input.value === state.preset;
        });
        $('hud-enabled').checked = state.hud;
        $('icon-enabled').checked = state.icon;
        $('text-enabled').checked = state.text;
        $('shader-enabled').checked = state.shader;
        $('partner-enabled').checked = state.partnerEnabled;
        $('partner-pinned').checked = state.partnerPinned;
        $('size').value = String(state.size);
        $('size-value').textContent = String(state.size);
        $('pos-x').value = String(state.posX);
        $('pos-x-value').textContent = state.posX.toFixed(3);
        $('default-anchor').checked = state.defaultAnchor;
        $('pos-y').disabled = state.defaultAnchor;
        $('pos-y').value = String(state.defaultAnchor ? 0.5 : state.posY);
        $('pos-y-value').textContent = state.defaultAnchor ? '-1.000' : state.posY.toFixed(3);
        $('language').value = state.language;
        $('screen').value = state.screen;
        $('zoom').value = String(state.zoom);
        $('speed').value = String(state.speed);
        $('speed-value').textContent = state.speed.toFixed(2) + '×';
        $('lease').value = String(state.leaseSeconds);
        $('lease-value').textContent = state.leaseSeconds.toFixed(1);
        $('partner-icon').value = state.partnerIcon;
        $('auto-cycle').checked = state.autoCycle;
        $('pause').textContent = state.paused ? '继续' : '暂停';
    }

    // ------------------------------------------------------------------ boot

    applyQuery();
    syncControls();
    applyScreen();
    applyZoom();
    restartLease(wallMs);
    if (state.partnerEnabled && state.paused) {
        partner.shown = { iconId: state.partnerIcon, leaseUntil, duration: state.leaseSeconds * 1000 };
        partner.shownSince = renderMs - CROSSFADE_MILLIS;
    }
    $('asset-status').textContent = '模型已加载 · ' + model.moduleId;
    transition.target = currentParams();
    transition.from = transition.target;
    transition.duration = transitionMillisFor(transition.from, transition.target);
    transition.startedAt = renderMs;
    requestAnimationFrame(frame);
})();
