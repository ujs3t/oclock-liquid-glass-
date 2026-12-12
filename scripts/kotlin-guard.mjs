// Cheap structural guard for the hand-written Kotlin that CI compiles. It cannot replace kotlinc,
// but it catches the two mistakes that actually reached CI: ctor params used without storage and
// unbalanced braces/parens in a file we replaced wholesale.
import { readFileSync } from 'node:fs';

const files = [
  'android/app/src/main/java/com/oclock/liquidglass/LiquidGlassSwitchView.kt',
  'android/app/src/main/java/com/oclock/liquidglass/LiquidGlassSwitchPainter.kt'
];

let failed = false;
for (const file of files) {
  const src = readFileSync(file, 'utf8');
  const code = src
    .split('\n')
    .map((l) => l.split('//')[0])
    .join('\n');
  const braces = [...code].reduce((n, c) => n + (c === '{' ? 1 : c === '}' ? -1 : 0), 0);
  const parens = [...code].reduce((n, c) => n + (c === '(' ? 1 : c === ')' ? -1 : 0), 0);
  if (braces !== 0 || parens !== 0) {
    console.error(`${file}: unbalanced braces=${braces} parens=${parens}`);
    failed = true;
  }
  // class Foo(x: Int) { ... x ... } without `val x` cannot compile.
  for (const m of code.matchAll(/class\s+(\w+)\s*\(([^)]*)\)[^{]*\{/g)) {
    const [, name, params] = m;
    // Class-level property declarations are what make a ctor param usable in methods.
    const body = code
      .slice(m.index + m[0].length, m.index + m[0].length + 3000)
      .split('\n    fun ')[0];
    for (const raw of params.split(',')) {
      const p = raw.trim();
      if (!p || p.startsWith('val ') || p.startsWith('var ') || !p.includes(':')) continue;
      const id = p.split(':')[0].trim();
      if (!/^[A-Za-z_]\w*$/.test(id)) continue;
      // Initialising a property from the param is fine (`var x = initial`); using it later is not.
      const usedOutsideInit = new RegExp(`\\b${id}\\b`).test(
        body
          .split('\n')
          .filter((line) => !/^\s*(private\s+)?(val|var)\s+\w+\s*=\s*/.test(line) ||
            !new RegExp(`=\\s*${id}\\s*$`).test(line))
          .join('\n')
      );
      if (usedOutsideInit) {
        console.error(`${file}: ${name} uses ctor param '${id}' without val/var`);
        failed = true;
      }
    }
  }
}
if (failed) process.exit(1);
console.log('kotlin guard: ok');
