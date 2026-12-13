// Checks of the cold-chain Grafana dashboard that need no database (YAW-244): `node --test deploy/grafana/coldchain/*.test.mjs`.
// The queries themselves are run against a real TimescaleDB with the real schema by GrafanaDashboardQueriesIT in ms-cold-chain.
import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const root = join(here, '..', '..', '..');
const dashboard = JSON.parse(readFileSync(join(here, 'dashboards', 'coldchain.json'), 'utf8'));
const datasourceDir = join(here, 'provisioning', 'datasources');

/** uid and type of every data source the provisioning files declare. */
function provisioned() {
  const found = new Map();
  for (const file of readdirSync(datasourceDir).filter((f) => f.endsWith('.yaml'))) {
    const text = readFileSync(join(datasourceDir, file), 'utf8');
    for (const block of text.split(/^ {2}- name:/m).slice(1)) {
      const uid = /^\s+uid:\s*(\S+)/m.exec(block)?.[1];
      const type = /^\s+type:\s*(\S+)/m.exec(block)?.[1];
      assert.ok(uid && type, `a data source without uid or type in ${file}`);
      found.set(uid, type);
    }
  }
  return found;
}

const allPanels = () => dashboard.panels.flatMap((p) => [p, ...(p.panels ?? [])]);
const targets = () => allPanels().flatMap((p) => (p.targets ?? []).map((t) => ({ panel: p, target: t })));

test('the dashboard is a plain JSON with a stable uid and unique panel ids', () => {
  assert.equal(dashboard.uid, 'yawar-coldchain');
  assert.ok(dashboard.title && dashboard.panels.length >= 10);
  const ids = allPanels().map((p) => p.id);
  assert.equal(new Set(ids).size, ids.length, 'panel ids are unique');
  assert.equal(dashboard.editable, false);
});

test('every panel and every query uses a data source that the provisioning declares, of the right type', () => {
  const sources = provisioned();
  assert.ok(sources.has('yawar-coldchain-pg') && sources.has('prometheus'));
  for (const { panel, target } of targets()) {
    for (const ds of [panel.datasource, target.datasource]) {
      assert.ok(ds?.uid, `panel "${panel.title}" has no data source`);
      assert.ok(sources.has(ds.uid), `panel "${panel.title}": data source ${ds.uid} is not provisioned`);
      assert.equal(sources.get(ds.uid), ds.type, `panel "${panel.title}": ${ds.uid} has another type`);
    }
    assert.equal(panel.datasource.uid, target.datasource.uid, `panel "${panel.title}" mixes data sources`);
  }
  for (const v of dashboard.templating.list.filter((v) => v.datasource)) {
    assert.ok(sources.has(v.datasource.uid), `variable ${v.name}: data source not provisioned`);
  }
});

test('the SQL panels are bounded: whatever reads the time series filters on the time range', () => {
  const sql = targets().filter(({ target }) => target.rawSql);
  assert.ok(sql.length >= 10);
  for (const { panel, target } of sql) {
    assert.equal(target.rawQuery, true);
    assert.match(target.format, /^(table|time_series)$/);
    if (/\b(FROM|JOIN)\s+(reading|reading_5min)\b/i.test(target.rawSql)) {
      assert.match(target.rawSql, /\$__timeFilter\(/, `panel "${panel.title}" reads readings without a time filter`);
    }
    assert.ok(!/;\s*\S/.test(target.rawSql), `panel "${panel.title}" has more than one statement`);
    assert.ok(!/\b(INSERT|UPDATE|DELETE|DROP|ALTER|CREATE|TRUNCATE|GRANT)\b/i.test(target.rawSql), `panel "${panel.title}" is not a read`);
  }
});

test('every variable a query uses is defined, and the list of rows is limited', () => {
  const defined = new Set(['__interval', '__interval_ms', '__timeFilter', '__timeGroupAlias', '__timeFrom', '__timeTo', '__rate_interval', '__range',
    ...dashboard.templating.list.map((v) => v.name)]);
  for (const { panel, target } of targets()) {
    for (const text of [target.rawSql, target.expr].filter(Boolean)) {
      for (const [, name] of text.matchAll(/\$\{?(\w+)/g)) {
        assert.ok(defined.has(name), `panel "${panel.title}" uses $${name}, which is not defined`);
      }
    }
    if (panel.type === 'table') {
      assert.match(target.rawSql, /\bLIMIT\s+\d+/i, `table "${panel.title}" has no LIMIT`);
    }
  }
});

test('no free-text variable reaches a query: only a fixed list or a value built by a query', () => {
  const free = dashboard.templating.list.filter((v) => ['textbox', 'constant'].includes(v.type)).map((v) => v.name);
  for (const { panel, target } of targets()) {
    for (const text of [target.rawSql, target.expr].filter(Boolean)) {
      for (const name of free) {
        assert.ok(!new RegExp(`\\$\\{?${name}\\b`).test(text),
          `panel "${panel.title}" puts the free-text variable ${name} into a query`);
      }
    }
  }
  // The one number the SQL uses, the silence limit, is a fixed list.
  const stale = dashboard.templating.list.find((v) => v.name === 'stale_seconds');
  assert.equal(stale.type, 'custom');
  assert.deepEqual(stale.options.map((o) => o.value), ['30', '60', '120', '300']);
  assert.equal(stale.options.filter((o) => o.selected).map((o) => o.value).join(), '60');
  assert.ok(!stale.multi && !stale.includeAll);
  // The URL (var-stale_seconds=...) cannot add a value of its own: the list is the whole set of values.
  assert.equal(stale.allowCustomValue, false);
});

test('an empty list of fridges is still valid SQL: the selection is an array, never IN ()', () => {
  // With no fridge registered, $fridge expands to nothing: IN () is a syntax error, ARRAY[]::uuid[] matches no row.
  let checked = 0;
  for (const { panel, target } of targets()) {
    if (target.rawSql && /\$\{?fridge\b/.test(target.rawSql)) {
      assert.ok(!/\bIN\s*\(\s*\$\{?fridge/i.test(target.rawSql), `panel "${panel.title}" uses IN ($fridge)`);
      assert.match(target.rawSql, /=\s*ANY\(ARRAY\[\$\{?fridge\}?\]::uuid\[\]\)/);
      checked++;
    }
  }
  assert.ok(checked >= 4, 'the panels that use the fridge selection were found');
});

test('the range of a fridge comes from the fridge table, and long intervals read the continuous aggregate', () => {
  const temperature = allPanels().find((p) => /^temperature per fridge/i.test(p.title));
  const byRef = Object.fromEntries(temperature.targets.map((t) => [t.refId, t.rawSql]));
  for (const ref of ['B', 'C']) {
    assert.ok(!/\b(reading|reading_5min)\b/i.test(byRef[ref]), `the range query ${ref} must not read readings`);
    assert.match(byRef[ref], /\$__timeFrom\(\)/);
    assert.match(byRef[ref], /\$__timeTo\(\)/);
  }
  assert.match(byRef.A, /\$__interval_ms\s*<\s*300000/);
  assert.match(byRef.A, /\$__interval_ms\s*>=\s*300000/);
  assert.match(byRef.A, /FROM reading_5min/);
  const perDay = allPanels().find((p) => /excursions per day/i.test(p.title));
  assert.match(perDay.targets[0].rawSql, /date_trunc\('day', started_at, 'America\/Guayaquil'\)/);
});

test('the panels fit the 24-column grid without overlapping', () => {
  const cells = allPanels().map((p) => p.gridPos);
  for (const g of cells) {
    assert.ok(g.x >= 0 && g.w > 0 && g.x + g.w <= 24, `bad grid ${JSON.stringify(g)}`);
  }
  for (let i = 0; i < cells.length; i++) {
    for (let j = i + 1; j < cells.length; j++) {
      const a = cells[i];
      const b = cells[j];
      const overlap = a.x < b.x + b.w && b.x < a.x + a.w && a.y < b.y + b.h && b.y < a.y + a.h;
      assert.ok(!overlap, `panels ${i} and ${j} overlap`);
    }
  }
});

test('the panels the story asks for are there', () => {
  const titles = allPanels().map((p) => p.title.toLowerCase()).join('\n');
  for (const wanted of ['temperature per fridge', 'fridges now', 'open excursions', 'excursions per day', 'ingestion rate',
    'publish retries', 'ingest lag', 'poison', 'unknown']) {
    assert.ok(titles.includes(wanted), `no panel about "${wanted}"`);
  }
  const range = allPanels().find((p) => /allowed range/i.test(p.title));
  assert.ok(range.fieldConfig.overrides.some((o) => /min\|max/.test(o.matcher.options)), 'the range band is styled');
});

test('the metrics the panels query are the ones ms-cold-chain registers', () => {
  const java = [];
  const walk = (dir) => {
    for (const entry of readdirSync(dir, { withFileTypes: true })) {
      const path = join(dir, entry.name);
      if (entry.isDirectory()) walk(path);
      else if (entry.name.endsWith('.java')) java.push(readFileSync(path, 'utf8'));
    }
  };
  walk(join(root, 'ms-cold-chain', 'src', 'main', 'java'));
  const source = java.join('\n');
  const counters = new Set();
  const gauges = new Set();
  for (const [, kind, name] of source.matchAll(/(Counter|Gauge)\.builder\("(coldchain\.[\w.]+)"/g)) {
    (kind === 'Counter' ? counters : gauges).add(name.replaceAll('.', '_'));
  }
  assert.ok(counters.size >= 5 && gauges.size >= 1, 'no meters found in the source');
  for (const { panel, target } of targets().filter(({ target }) => target.expr)) {
    for (const [metric] of target.expr.matchAll(/coldchain_\w+/g)) {
      const base = metric.replace(/_total$/, '');
      const known = metric.endsWith('_total') ? counters.has(base) : gauges.has(metric);
      assert.ok(known, `panel "${panel.title}": ${metric} is not a counter (+_total) or gauge of the service`);
    }
  }
});

test('no password or token is written in the provisioning files', () => {
  const files = [...readdirSync(datasourceDir).map((f) => join(datasourceDir, f)),
    join(here, 'provisioning', 'dashboards', 'coldchain.yaml')];
  for (const file of files) {
    const text = readFileSync(file, 'utf8');
    for (const [, value] of text.matchAll(/^\s+(?:password|basicAuthPassword|token|apiKey):\s*(\S+)/gm)) {
      assert.match(value, /^\$\w+$/, `${file}: a secret must be an environment reference, not ${value}`);
    }
  }
});
