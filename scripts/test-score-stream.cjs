// node scripts/test-score-stream.cjs (Node 20+)
const fs = require('node:fs');
const vm = require('node:vm');
const assert = require('node:assert/strict');
const html = fs.readFileSync(__dirname + '/../src/main/resources/static/index.html', 'utf8');
const renders = [];
const page = {
    TextDecoderStream,
    document: { getElementById: () => ({ set textContent(value) { renders.push(value); } }) }
};
vm.runInNewContext(html.match(/<script>([\s\S]*?)<\/script>/)[1], page);

const frame = (name, data) => 'event:' + name + '\r\ndata:' + JSON.stringify(data) + '\r\n\r\n';
function read(text) {
    return page.readScore(new ReadableStream({ start(controller) {
        for (const byte of Buffer.from(text)) controller.enqueue(Uint8Array.of(byte));
        controller.close();
    }}));
}

(async () => {
    const score = {technicalScore: 8, expressionScore: 7, logicScore: 9, suggestion: '举例说明\n"并发" <b>案例</b>'};
    const raw = JSON.stringify(score);
    const split = raw.indexOf('说明');
    const first = frame('delta', {text:raw.slice(0, split)});
    const done = frame('done', score);
    await read(first + frame('delta', {text:raw.slice(split)}) + done);
    assert.ok(renders[0].endsWith('举例'));
    assert.ok(renders.at(-1).includes(score.suggestion));
    assert.ok(renders.at(-1).includes('7 / 10'));
    await read(done);
    assert.ok(renders.at(-1).includes('9 / 10'));
    await assert.rejects(read(first), /连接中断/);
    await assert.rejects(read(first + frame('error', {message:'评分超时'})), /评分超时/);
    console.log('SSE page tests passed');
})().catch(error => { console.error(error); process.exitCode = 1; });
