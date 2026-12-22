const { execFileSync } = require('child_process');
const path = require('path');

/**
 * Signs the Mac app without a certificate. Apple silicon doesn't run unsigned apps,
 * and electron-builder leaves the app unsigned when there is no developer certificate.
 */
exports.default = async ({ appOutDir, packager, electronPlatformName }) => {
  if (electronPlatformName !== 'darwin') return;
  if (process.platform !== 'darwin') {
    console.warn('Not signing the app, because that only works on a Mac.');
    return;
  }
  const app = path.join(appOutDir, `${packager.appInfo.productFilename}.app`);
  execFileSync('codesign', ['--force', '--deep', '--sign', '-', app], { stdio: 'inherit' });
};
