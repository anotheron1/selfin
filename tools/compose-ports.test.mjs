// Порты compose — только на этой машине: порт без адреса Docker публикует на всех адресах, мимо брандмауэра.
// Спека: docs/superpowers/specs/2026-12-22-s11-secrets-and-stand-design.md
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';

/** Строки списков `ports:` файла compose, с отступом и без. Запись в строку (`ports: [...]`) — тоже строка: проверку она не пройдёт. */
function published(text) {
  const ports = [];
  let indent = null;
  for (const line of text.split(/\r?\n/).map((l) => l.replace(/(^|\s)#.*$/, '').trimEnd()).filter(Boolean)) {
    const pad = line.search(/\S/);
    const key = line.match(/^\s*ports:\s*(?:!override)?\s*(.*)$/);
    if (key) {
      indent = pad;
      if (key[1]) ports.push(key[1]);
    } else if (indent !== null && (pad > indent || (pad === indent && line[pad] === '-'))) ports.push(line.trim());
    else indent = null;
  }
  return ports;
}

for (const [file, count] of [['docker-compose.yml', 3], ['docker-compose.test.yml', 4], ['deploy/docker-compose.yml', 2]]) {
  test(`${file} — порты только на 127.0.0.1`, () => {
    const ports = published(readFileSync(new URL(`../${file}`, import.meta.url), 'utf8'));
    assert.equal(ports.length, count);
    for (const port of ports) assert.match(port, /^- "127\.0\.0\.1:/);
  });
}
