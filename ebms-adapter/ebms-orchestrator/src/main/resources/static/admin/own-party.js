/**
 * Bepaalt de verzendrichting in de Admin UI op basis van het antwoord van
 * GET /api/admin/cpa/{cpaId}/own-party (de server beslist, de UI toont alleen).
 *
 * Parties: [{ oin, ... }] uit de CPA-XML. ownParty: { status, ownPartyId, partnerPartyIds, message } of null.
 * Resultaat: { blocked, message, sender, receivers }.
 */
(function (root) {
  const BLOCKED_DEFAULT = 'Eigen partij kon niet worden bepaald';

  function blocked(message) {
    return { blocked: true, message: message || BLOCKED_DEFAULT, sender: null, receivers: [] };
  }

  function orientParties(parties, ownParty) {
    if (!ownParty || (ownParty.status !== 'OK' && ownParty.status !== 'LOOPBACK')) {
      return blocked(ownParty && ownParty.message);
    }
    const list = parties || [];
    const sender = list.find((p) => p.oin === ownParty.ownPartyId);
    if (!sender) {
      return blocked('Eigen partij ' + ownParty.ownPartyId + ' komt niet voor in de CPA-XML');
    }
    const partnerIds = ownParty.partnerPartyIds || [];
    const receivers = [];
    partnerIds.forEach((oin) => {
      const party = list.find((p) => p.oin === oin);
      if (party && !receivers.includes(party)) receivers.push(party);
    });
    // Loopback met één partij: de eigen partij is ook de ontvanger.
    return { blocked: false, message: null, sender, receivers: receivers.length ? receivers : [sender] };
  }

  /** Haalt own-party op; elke fout wordt een nette "geblokkeerd"-uitkomst (nooit een gok). */
  async function fetchOwnParty(cpaId, fetchFn) {
    try {
      const res = await fetchFn('/api/admin/cpa/' + encodeURIComponent(cpaId) + '/own-party');
      if (!res.ok) {
        return { error: BLOCKED_DEFAULT + ' (HTTP ' + res.status + ')' };
      }
      return { ownParty: await res.json() };
    } catch (err) {
      return { error: BLOCKED_DEFAULT + ': ' + (err && err.message ? err.message : err) };
    }
  }

  const api = { orientParties, fetchOwnParty };
  if (typeof module !== 'undefined' && module.exports) {
    module.exports = api;
  } else {
    root.OwnParty = api;
  }
})(typeof window !== 'undefined' ? window : globalThis);
