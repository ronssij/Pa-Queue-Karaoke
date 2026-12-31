// Signs without an identity, which Apple chips need to run an app at all.
// electron-builder's own way ("identity": "-") picks any personal certificate with a hyphen in its name.
const { execFileSync } = require('node:child_process');
exports.default = ({ app }) => execFileSync('codesign', ['--force', '--deep', '--sign', '-', app], { stdio: 'inherit' });
