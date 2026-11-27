// Draaien: node --test ebms-adapter/ebms-orchestrator/src/test/js/own-party.test.js
const test = require('node:test');
const assert = require('node:assert/strict');
const { orientParties, fetchOwnParty } = require('../../main/resources/static/admin/own-party.js');

const OWN = '00000001851407742000';
const PARTNER = '00000002003214345002';
const own = { oin: OWN, name: 'Wij' };
const partner = { oin: PARTNER, name: 'Partner' };
const ok = { status: 'OK', ownPartyId: OWN, partnerPartyIds: [PARTNER] };

test('eigen partij staat links, ongeacht de volgorde in de CPA', () => {
  for (const parties of [[own, partner], [partner, own]]) {
    const r = orientParties(parties, ok);
    assert.equal(r.blocked, false);
    assert.equal(r.sender.oin, OWN);
    assert.deepEqual(r.receivers.map((p) => p.oin), [PARTNER]);
  }
});

test('loopback: eerste partij is verzender, de rest ontvanger', () => {
  const r = orientParties([own, partner], { status: 'LOOPBACK', ownPartyId: OWN, partnerPartyIds: [PARTNER] });
  assert.equal(r.blocked, false);
  assert.equal(r.sender.oin, OWN);
  assert.deepEqual(r.receivers.map((p) => p.oin), [PARTNER]);
});

test('loopback met één partij pingt zichzelf', () => {
  const r = orientParties([own], { status: 'LOOPBACK', ownPartyId: OWN, partnerPartyIds: [] });
  assert.equal(r.blocked, false);
  assert.deepEqual(r.receivers, [own]);
});

test('UNKNOWN en AMBIGUOUS blokkeren met de melding van de server', () => {
  for (const status of ['UNKNOWN', 'AMBIGUOUS']) {
    const r = orientParties([own, partner], { status, message: 'geen match' });
    assert.equal(r.blocked, true);
    assert.equal(r.message, 'geen match');
    assert.equal(r.sender, null);
  }
});

test('ontbrekend antwoord blokkeert (geen gok)', () => {
  const r = orientParties([own, partner], null);
  assert.equal(r.blocked, true);
  assert.match(r.message, /niet worden bepaald/);
});

test('eigen partij die niet in de CPA-XML staat blokkeert', () => {
  const r = orientParties([partner], ok);
  assert.equal(r.blocked, true);
  assert.match(r.message, new RegExp(OWN));
});

test('fetchOwnParty: HTTP-fout en netwerkfout worden een foutmelding', async () => {
  const http = await fetchOwnParty('cpa-1', async () => ({ ok: false, status: 503 }));
  assert.match(http.error, /HTTP 503/);
  const net = await fetchOwnParty('cpa-1', async () => { throw new Error('offline'); });
  assert.match(net.error, /offline/);
});

test('fetchOwnParty: roept het own-party endpoint aan met geëscapete cpaId', async () => {
  let url;
  const r = await fetchOwnParty('cpa/1', async (u) => { url = u; return { ok: true, json: async () => ok }; });
  assert.equal(url, '/api/admin/cpa/cpa%2F1/own-party');
  assert.deepEqual(r.ownParty, ok);
});
