import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { ensureChromeForTestingInstalled } from './cft-utils.mjs';

const projectRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const requestedBuildId = process.env.TECHPULSE_CFT_BUILD_ID ?? 'stable';

const installInfo = await ensureChromeForTestingInstalled({
  projectRoot,
  requestedBuildId,
});

console.log(JSON.stringify(installInfo, null, 2));
