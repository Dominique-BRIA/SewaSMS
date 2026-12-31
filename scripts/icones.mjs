// Convertit les icônes Lucide (licence ISC) en dessins vectoriels Android.
// Usage : node scripts/icones.mjs <dossier lucide-react/dist/esm/icons>
import fs from 'fs';
const L = process.argv[2].replace(/\/?$/, '/'), D = 'app/src/main/res/drawable/';
const noms = ['arrow-left', 'x', 'search', 'settings', 'ellipsis-vertical', 'image', 'send-horizontal', 'check-check', 'clock', 'circle-alert',
  'refresh-cw', 'radio-off', 'download', 'square-pen', 'shield-check', 'trash-2', 'chevron-right', 'message-square', 'users', 'smartphone',
  'gauge', 'share-2', 'check', 'mic', 'play', 'pause', 'square'];
// Les commandes de lecture sont pleines, pour rester lisibles sur un bouton rond.
const pleines = ['play', 'pause', 'square'];
const n = x => +(+x).toFixed(3);
const forme = ([g, a]) => {
  if (g === 'path') return a.d;
  if (g === 'line') return `M${a.x1} ${a.y1}L${a.x2} ${a.y2}`;
  if (g === 'polyline') return 'M' + a.points.trim().split(/\s+/).join('L');
  if (g === 'circle') return `M${n(+a.cx - +a.r)} ${a.cy}a${a.r} ${a.r} 0 1 0 ${2 * a.r} 0a${a.r} ${a.r} 0 1 0 ${-2 * a.r} 0`;
  if (g === 'rect') {
    const [x, y, l, h, r] = [+a.x || 0, +a.y || 0, +a.width, +a.height, +(a.rx || a.ry || 0)];
    return `M${x + r} ${y}h${l - 2 * r}a${r} ${r} 0 0 1 ${r} ${r}v${h - 2 * r}a${r} ${r} 0 0 1 ${-r} ${r}h${2 * r - l}a${r} ${r} 0 0 1 ${-r} ${-r}v${2 * r - h}a${r} ${r} 0 0 1 ${r} ${-r}z`;
  }
  throw Error(g);
};
for (const nom of noms) {
  let s = fs.readFileSync(L + nom + '.mjs', 'utf8');
  const alias = /from '\.\/(.+?\.mjs)'/.exec(s);
  if (alias) s = fs.readFileSync(L + alias[1], 'utf8');
  const { node } = Function('return ' + /__iconData = (\{[\s\S]*?\n\});/.exec(s)[1])();
  const miroir = nom === 'arrow-left' || nom === 'send-horizontal' || nom === 'chevron-right';
  fs.writeFileSync(D + 'ic_' + nom.replace(/-/g, '_') + '.xml', `<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp"
    android:height="24dp"${miroir ? '\n    android:autoMirrored="true"' : ''}
    android:viewportWidth="24"
    android:viewportHeight="24">
${node.map(x => `    <path
        android:pathData="${forme(x)}"${pleines.includes(nom) ? '\n        android:fillColor="#000000"' : ''}
        android:strokeColor="#000000"
        android:strokeLineCap="round"
        android:strokeLineJoin="round"
        android:strokeWidth="1.75" />`).join('\n')}
</vector>
`);
}
console.log(noms.length, 'icônes');
