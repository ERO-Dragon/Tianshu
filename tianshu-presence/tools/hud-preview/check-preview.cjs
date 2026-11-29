// Browser regression check for the standalone HUD preview. Requires Playwright and its Chromium browser.
const assert = require('node:assert/strict');
const path = require('node:path');
const { pathToFileURL } = require('node:url');
const { chromium } = require('playwright');

async function check() {
    const browser = await chromium.launch({ args: ['--enable-unsafe-swiftshader'] });
    try {
        const page = await browser.newPage();
        const errors = [];
        page.on('pageerror', error => errors.push(error.message));
        await page.addInitScript(() => {
            let nextFrame;
            let time = 0;
            window.requestAnimationFrame = callback => { nextFrame = callback; };
            window.advance = (delta = 0) => {
                time += delta;
                nextFrame(time);
            };
        });
        const url = pathToFileURL(path.join(__dirname, 'index.html'));
        url.search = 'primary=IDLE&paused=1&screen=1280x720@2&anchor=0&posx=0.25&posy=0.5&size=64';
        await page.goto(url.href);
        const result = await page.evaluate(() => {
            const byId = id => document.getElementById(id);
            const model = JSON.parse(byId('presence-hud-model').textContent);
            function input(id, value, event) {
                byId(id).value = value;
                byId(id).dispatchEvent(new Event(event));
            }
            function rows() {
                return Object.fromEntries(Array.from(byId('readout').querySelectorAll('dt'),
                    key => [key.textContent, key.nextElementSibling.textContent]));
            }
            function imageData() {
                const gl = byId('shader-canvas').getContext('webgl2');
                const data = new Uint8Array(128 * 128 * 4);
                gl.readPixels(256, 296, 128, 128, gl.RGBA, gl.UNSIGNED_BYTE, data);
                return data;
            }
            function pixels() {
                const data = imageData();
                let nonempty = 0;
                for (let i = 3; i < data.length; i += 4) if (data[i]) nonempty++;
                return nonempty;
            }
            function advance(ms) {
                while (ms >= 100) { window.advance(100); ms -= 100; }
                if (ms > 0) window.advance(ms);
            }
            advance(100);
            const centre = rows()['中心'];
            const shaderPixels = [pixels()];
            document.querySelector('[value="PRESET_FIVE"]').click();
            advance(100);
            shaderPixels.push(pixels());
            byId('shader-enabled').click();
            advance(100);
            shaderPixels.push(pixels());
            byId('shader-enabled').click();
            byId('pause').click();
            const states = [];
            for (const button of document.querySelectorAll('[data-primary]')) {
                button.click();
                advance(model.constants.PresenceIconElementController.LOADING_TRANSITION_MILLIS + 100);
                const row = rows();
                const primary = button.dataset.primary;
                const expected = model.visualParameters[model.visualStateOf[primary]];
                states.push(row['视觉状态'] === primary
                    && ['intensity', 'speed', 'convergence', 'pulse', 'loadingBlend'].every(
                        key => row[key] === (key === 'loadingBlend' ? Number(primary === 'LOADING') : expected[key]).toFixed(3)));
            }
            byId('pause').click();
            const frozenClock = rows()['渲染时钟'];
            input('size', '96', 'input');
            advance(100);
            const paused = rows()['渲染时钟'] === frozenClock && rows()['尺寸'] === '96.0 px';
            input('language', 'en_us', 'change');
            advance(100);
            const translated = rows()['文字'] === model.texts.en_us.reconnecting;
            byId('pause').click();
            document.querySelector('[data-primary="IDLE"]').click();
            input('lease', '2', 'input');
            byId('partner-enabled').click();
            advance(400);
            const ring = () => parseInt(rows()['伙伴环'], 10);
            const initial = ring();
            advance(900);
            const elapsed = ring();
            byId('restart-lease').click();
            advance(300);
            const renewed = ring();
            input('partner-icon', 'moon', 'change');
            advance(100);
            byId('partner-enabled').click();
            advance(100);
            const leaving = ring();
            advance(400);
            const gone = ring();
            const fullSize = rows()['着色器尺寸'];
            byId('partner-pinned').click();
            byId('partner-enabled').click();
            advance(400);
            const splitSize = rows()['着色器尺寸'];
            input('partner-icon', 'tile', 'change');
            advance(3000);
            const pinned = ring() === 0 && rows()['着色器尺寸'] === splitSize
                && parseFloat(splitSize) < parseFloat(fullSize);
            const visibility = [];
            for (const primary of ['LOADING', 'ERROR', 'RECONNECTING', 'IDLE', 'LISTENING', 'THINKING', 'RESPONDING']) {
                document.querySelector('[data-primary="' + primary + '"]').click();
                advance(400);
                const permitted = ['IDLE', 'LISTENING', 'THINKING', 'RESPONDING'].includes(primary);
                visibility.push(rows()['着色器尺寸'] === (permitted ? splitSize : fullSize));
            }
            byId('partner-enabled').click();
            advance(500);
            const restored = rows()['着色器尺寸'] === fullSize;
            document.querySelector('[value="PRESET_THREE"]').click();
            input('size', '16', 'input');
            const prototype = [];
            for (const button of document.querySelectorAll('[data-primary]')) {
                button.click();
                advance(1600);
                const row = rows();
                prototype.push(row['视觉状态'] === button.dataset.primary && pixels() > 0
                    && Number(row.loadingBlend) === Number(button.dataset.primary === 'LOADING'));
            }
            document.querySelector('[data-primary="LOADING"]').click();
            advance(1600);
            document.querySelector('[data-primary="IDLE"]').click();
            advance(450);
            const handoff = Number(rows().loadingBlend);
            const dotPixels = pixels();
            advance(450);
            const idlePixels = pixels();
            input('size', '64', 'input');
            advance(100);
            const idle = imageData();
            document.querySelector('[data-primary="ERROR"]').click();
            advance(240);
            const middle = imageData();
            byId('pause').click();
            document.querySelector('[data-primary="LISTENING"]').click();
            advance(100);
            const continuous = imageData().every((value, i) => value === middle[i]);
            document.querySelector('[data-primary="ERROR"]').click();
            byId('pause').click();
            advance(1100);
            const error = imageData();
            // The glass edge passes through pixels outside both endpoint silhouettes.
            let fusedPixels = 0;
            for (let i = 3; i < middle.length; i += 4) {
                if (middle[i] > 175 && idle[i] < 50 && error[i] < 50) fusedPixels++;
            }
            const pearlCenterAlpha = idle[(64 * 128 + 64) * 4 + 3];
            document.querySelector('[value="PRESET_FOUR"]').click();
            input('size', '16', 'input');
            const auroraStates = [];
            for (const button of document.querySelectorAll('[data-primary]')) {
                button.click();
                advance(1000);
                auroraStates.push(rows()['视觉状态'] === button.dataset.primary && pixels() > 0);
            }
            document.querySelector('[data-primary="LOADING"]').click();
            advance(1000);
            byId('pause').click();
            const loadingFour = imageData();
            document.querySelector('[value="PRESET_FIVE"]').click();
            advance(100);
            // Allow one framebuffer quantisation step between the two linked programs.
            const sharedLoading = imageData().every((value, i) => i % 4 !== 3 || Math.abs(value - loadingFour[i]) <= 1);
            byId('pause').click();
            const volumeStates = [];
            for (const button of document.querySelectorAll('[data-primary]')) {
                button.click();
                advance(1000);
                volumeStates.push(rows()['视觉状态'] === button.dataset.primary && pixels() > 0);
            }
            return { centre, shaderPixels, prototype, auroraStates, volumeStates, sharedLoading, handoff, dotPixels, idlePixels, continuous, fusedPixels, pearlCenterAlpha, status: byId('shader-status').textContent,
                states, paused, translated, initial, elapsed, renewed, leaving, gone, pinned, restored, visibility };
        });
        assert.deepEqual(errors, []);
        assert.equal(result.centre, '160, 180');
        assert.ok(result.shaderPixels[0] > 0 && result.shaderPixels[1] > 0);
        assert.equal(result.shaderPixels[2], 0);
        assert.match(result.status, /Aurora Glass.*Singing Strings.*Shifting Forms/);
        assert.ok(result.volumeStates.length === 7 && result.volumeStates.every(Boolean));
        assert.ok(result.auroraStates.length === 7 && result.auroraStates.every(Boolean) && result.sharedLoading);
        assert.ok(result.prototype.length === 7 && result.prototype.every(Boolean));
        assert.ok(result.continuous && result.fusedPixels > 0);
        assert.ok(result.pearlCenterAlpha > 65 && result.pearlCenterAlpha < 160);
        assert.ok(Math.abs(result.handoff - 0.5) < 0.15 && result.dotPixels > 0 && result.dotPixels < result.idlePixels);
        assert.ok(result.states.length === 7 && result.states.every(Boolean));
        assert.ok(result.paused && result.translated && result.pinned && result.restored && result.visibility.every(Boolean));
        assert.ok(result.initial > result.elapsed && result.renewed > result.elapsed);
        assert.ok(result.leaving > 0 && result.gone === 0);
        console.log('HUD preview passed', result);
    } finally {
        await browser.close();
    }
}

check().catch(error => { console.error(error); process.exitCode = 1; });
