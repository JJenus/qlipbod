'use strict';

// The invite is in the URL fragment (never sent to the server). This script turns it into an Android intent that opens the
// app, or, when the app is missing, lands back on this page with install help. Pure helpers are exported for node tests.
const PACKAGE = 'dev.qlipbod.app.android';

function parseQuery(query) {
  const out = {};
  String(query || '').split('&').forEach((pair) => {
    const eq = pair.indexOf('=');
    if (eq <= 0) return;
    try { out[pair.slice(0, eq)] = decodeURIComponent(pair.slice(eq + 1).replace(/\+/g, '%20')); } catch (e) { /* skip a malformed value */ }
  });
  return out;
}

function buildIntentUrl(query, origin) {
  const fallback = origin + '/join?install=1#' + query;
  return 'intent://pair?' + query + '#Intent;scheme=qlipbod;package=' + PACKAGE +
    ';S.browser_fallback_url=' + encodeURIComponent(fallback) + ';end';
}

function buildAppLink(query) { return 'qlipbod://pair?' + query; }

function platform(userAgent) {
  if (/Android/i.test(userAgent)) return 'android';
  if (/iPhone|iPad|iPod/i.test(userAgent)) return 'ios';
  return 'other';
}

if (typeof module !== 'undefined') module.exports = { parseQuery, buildIntentUrl, buildAppLink, platform };

if (typeof document !== 'undefined') {
  const $ = (id) => document.getElementById(id);
  const query = location.hash.replace(/^#/, '');
  const kind = platform(navigator.userAgent);
  const params = parseQuery(query);
  if (!params.k || !params.fp) {
    $('sub').textContent = '';
    $('broken').hidden = false;
  } else {
    const name = params.n || 'your computer';
    $('title').textContent = 'Connect with ' + name;
    $('sub').textContent = 'Open Qlipbod to finish. You’ll be asked to confirm.';
    if (kind === 'android') {
      $('android').hidden = false;
      $('install').hidden = false;
      $('open').href = buildIntentUrl(query, location.origin);
      $('direct').href = buildAppLink(query);
      if (/(^|&)install=1(&|$)/.test(location.search.slice(1))) $('notInstalled').hidden = false;
      fetch('/info.json').then((r) => r.json()).then((info) => {
        if (info.apkBytes > 0) $('size').textContent = 'About ' + Math.max(1, Math.round(info.apkBytes / 1048576)) + ' MB, straight from your computer.';
        else $('size').textContent = 'Downloads from the Qlipbod releases page.';
      }).catch(() => {});
    } else if (kind === 'ios') {
      $('ios').hidden = false;
    } else {
      $('other').hidden = false;
    }
  }
}
