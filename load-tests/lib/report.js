// Renders the end-of-test data of the appointments scripts (handleSummary) as Markdown and console text. It only reads
// the summary object k6 hands over, so it is shared by the four scripts and needs no test run of its own.

export const GATE = 'gw:yes';                                     // tag of every request sent by a virtual user
export const DURATION_KEY = `http_req_duration{expected_response:true,${GATE}}`;
export const FAILED_KEY = `http_req_failed{${GATE}}`;
export const REQS_KEY = `http_reqs{${GATE}}`;

function metric(data, name) {
  const m = data.metrics[name];
  if (!m) return null;
  return m.values || m;   // k6 < 1.0 nests the numbers under `values`
}

function thresholdRows(data) {
  const rows = [];
  for (const name of Object.keys(data.metrics)) {
    const m = data.metrics[name];
    if (!m.thresholds) continue;
    for (const expr of Object.keys(m.thresholds)) {
      const t = m.thresholds[expr];
      const ok = typeof t === 'object' ? t.ok : !!t;
      rows.push({ metric: name, expr, ok });
    }
  }
  return rows;
}

const ms = (v) => (v === undefined || v === null ? 'n/a' : `${v.toFixed(0)} ms`);
const pct = (v) => (v === undefined || v === null ? 'n/a' : `${(v * 100).toFixed(2)} %`);

/**
 * @param opts.title    heading of the report
 * @param opts.profile  'short' or 'full'
 * @param opts.target   what the requests were sent to ('the gateway' unless the script sends them elsewhere)
 * @param opts.counters [{ label, metric }] custom counters to list (count)
 * @param opts.rates    [{ label, metric }] custom Rate metrics to list (share and counts)
 * @param opts.failedMetric the Rate that counts the errors instead of http_req_failed (cold chain: a shed 503 is not an error)
 * @param opts.failedLabel  label of that row
 * @param opts.extra    lines of Markdown appended before the thresholds (the stages of the stress test)
 * @param opts.hiddenThresholds regular expression of threshold metrics that are bookkeeping, not gates
 */
export function markdown(data, opts) {
  const dur = metric(data, DURATION_KEY);
  const failed = metric(data, opts.failedMetric || FAILED_KEY);
  const reqs = metric(data, REQS_KEY);
  const iterations = metric(data, 'iterations');
  const vus = metric(data, 'vus_max');
  const checks = metric(data, 'checks');
  const seconds = data.state && data.state.testRunDurationMs ? data.state.testRunDurationMs / 1000 : null;
  const out = [];
  out.push(`### ${opts.title} (k6, ${opts.profile})`);
  out.push('');
  out.push('| Metric | Value |');
  out.push('|---|---|');
  out.push(`| Duration | ${seconds === null ? 'n/a' : `${seconds.toFixed(0)} s`} |`);
  out.push(`| Virtual users (max) | ${vus ? (vus.max !== undefined ? vus.max : vus.value) : 'n/a'} |`);
  out.push(`| Iterations | ${iterations ? iterations.count : 0} |`);
  out.push(`| Requests to ${opts.target || 'the gateway'} | ${reqs ? reqs.count : 0} (${reqs ? reqs.rate.toFixed(1) : 0}/s) |`);
  out.push(`| p50 / p90 / p95 / p99 (expected responses) | ${dur ? [dur.med, dur['p(90)'], dur['p(95)'], dur['p(99)']].map(ms).join(' / ') : 'n/a'} |`);
  out.push(`| max | ${dur ? ms(dur.max) : 'n/a'} |`);
  out.push(`| ${opts.failedLabel || 'Unexpected responses (http_req_failed)'} | ${failed ? pct(failed.rate) : 'n/a'} |`);
  out.push(`| Checks passed / failed | ${checks ? `${checks.passes} / ${checks.fails}` : 'n/a'} |`);
  for (const c of opts.counters || []) {
    const m = metric(data, c.metric);
    out.push(`| ${c.label} | ${m ? m.count : 0} |`);
  }
  for (const c of opts.rates || []) {   // Rate metrics: the share of the requests, with the numbers behind it
    const m = metric(data, c.metric);
    out.push(`| ${c.label} | ${m ? `${pct(m.rate)} (${m.passes} of ${m.passes + m.fails})` : 'n/a'} |`);
  }
  out.push('');
  if (opts.extra && opts.extra.length > 0) {
    out.push(...opts.extra);
    out.push('');
  }
  const hidden = opts.hiddenThresholds ? new RegExp(opts.hiddenThresholds) : null;
  out.push('| Threshold | Metric | Result |');
  out.push('|---|---|---|');
  for (const r of thresholdRows(data)) {
    if (hidden && hidden.test(r.metric)) continue;
    out.push(`| \`${r.expr}\` | \`${r.metric}\` | ${r.ok ? 'passed' : '**FAILED**'} |`);
  }
  out.push('');
  return out.join('\n');
}

export function text(data, opts) {
  return markdown(data, opts).replace(/^### /gm, '').replace(/\*\*/g, '').replace(/`/g, '') + '\n';
}

/** The reports of one script: JSON (without setup data: it holds tokens), Markdown and the console text. */
export function outputs(data, name, opts) {
  delete data.setup_data;
  return {
    [`results/${name}.json`]: JSON.stringify(data, null, 2),
    [`results/${name}.md`]: markdown(data, opts),
    stdout: text(data, opts),
  };
}

export { metric };
