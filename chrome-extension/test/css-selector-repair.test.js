// node --test "chrome-extension/test/*.test.js" — digit-leading ids (Recruitify's id="6checkbox0") must resolve.
const test = require('node:test');
const assert = require('node:assert/strict');
const { idSelector, repairCssSelector, querySelectorLenient } = require('../css-selector-repair.js');

const DIGIT_ID = '6checkbox0';
const DIGIT_ID_SELECTOR = '[id="6checkbox0"]';

/** Root whose querySelector rejects "#<digit…>" the way a real engine does and records what it was asked. */
function createStrictRoot() {
  const asked = [];
  return {
    asked,
    querySelector(selector) {
      asked.push(selector);
      if (/#-?\d/.test(selector.replace(/\[[^\]]*\]/g, ''))) throw new SyntaxError(`'${selector}' is not a valid selector`);
      return { matched: selector };
    }
  };
}

test('idSelector keeps plain ids short and quotes the ones CSS forbids', () => {
  assert.equal(idSelector('email'), '#email');
  assert.equal(idSelector(DIGIT_ID), DIGIT_ID_SELECTOR);
  assert.equal(idSelector('a"b'), '[id="a\\"b"]');
});

test('repairCssSelector rewrites every digit-leading id token and nothing else', () => {
  assert.equal(repairCssSelector(`#${DIGIT_ID}`), DIGIT_ID_SELECTOR);
  assert.equal(repairCssSelector(`form #${DIGIT_ID} + label, #0checkbox2`), `form ${DIGIT_ID_SELECTOR} + label, [id="0checkbox2"]`);
  assert.equal(repairCssSelector('#email.wide'), '#email.wide');
});

test('querySelectorLenient retries a rejected selector with its ids repaired', () => {
  const root = createStrictRoot();
  assert.deepEqual(querySelectorLenient(root, `#${DIGIT_ID}`), { matched: DIGIT_ID_SELECTOR });
  assert.deepEqual(root.asked, [`#${DIGIT_ID}`, DIGIT_ID_SELECTOR]);
});

test('querySelectorLenient never rewrites a selector the engine accepts', () => {
  const root = createStrictRoot();
  const valid = 'a[href="#1"]';
  assert.deepEqual(querySelectorLenient(root, valid), { matched: valid });
  assert.deepEqual(root.asked, [valid]);
});

test('querySelectorLenient rethrows when there is nothing to repair', () => {
  const root = { querySelector() { throw new SyntaxError('bad'); } };
  assert.throws(() => querySelectorLenient(root, 'div >> span'), SyntaxError);
});
