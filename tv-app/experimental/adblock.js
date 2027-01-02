// Experimental, and against YouTube's terms. Only in apps built with ADBLOCK=1, never in a release.
// Runs before YouTube's player script and removes the list of ads from what the player is told to play.
(() => {
  const clean = (data) => {
    if (data && typeof data === 'object') for (const ads of ['adPlacements', 'adSlots', 'playerAds']) delete data[ads];
    return data;
  };
  const parse = JSON.parse;
  JSON.parse = function (...args) { return clean(parse.apply(this, args)); };
  const json = Response.prototype.json;
  Response.prototype.json = function () { return json.call(this).then(clean); };
})();
