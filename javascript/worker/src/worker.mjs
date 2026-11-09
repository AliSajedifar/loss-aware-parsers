import fs from 'node:fs';
import path from 'node:path';
import { parse } from '@babel/parser';
import { options } from './options.mjs';
import { extractContainer, materialize } from './containers.mjs';
import { project } from './project.mjs';
import { artifactBinding, sha } from './artifact.mjs';

const startup = performance.now();
const [requestPath, digest, configuredLimits] = process.argv.slice(2);
const job = path.dirname(path.resolve(requestPath));
let version = 'javascript-worker-file-r4'; const projection = 'javascript-worker-file-projection-r3';
const max = configuredLimits ? JSON.parse(Buffer.from(configuredLimits, 'base64').toString('utf8')) : { manifest_bytes: 1048576, record_bytes: 16777216, job_bytes: 268435456, stderr_bytes: 1048576, phase_ms: 120000 };
function check(value, reason) { if (!value) throw new Error(reason); }
function safe(name) {
  check(typeof name === 'string' && /^[A-Za-z0-9_.-]+(?:\/[A-Za-z0-9_.-]+)*$/.test(name) && !name.split('/').some(p => p === '.' || p === '..'), 'UNSAFE_BLOB_PATH');
  const full = path.resolve(job, name);
  check(full.startsWith(job + path.sep), 'PATH_ESCAPE');
  let part = job;
  for (const component of name.split('/')) { part = path.join(part, component); check(!fs.lstatSync(part).isSymbolicLink(), 'LINK_ESCAPE'); }
  check(fs.statSync(full).isFile() && fs.realpathSync(full).startsWith(fs.realpathSync(job) + path.sep), 'NOT_REGULAR_IN_ROOT');
  return full;
}
let fd;
try {
  check(process.version === 'v24.21.0', 'WRONG_NODE_VERSION');
  check(fs.statSync(requestPath).size <= max.manifest_bytes, 'MANIFEST_CAP');
  const raw = fs.readFileSync(safe(path.basename(requestPath)));
  check(sha(raw) === digest, 'REQUEST_HASH_MISMATCH');
  // Only host-generated, strictly prevalidated and separately hash-bound bytes enter JSON.parse.
  const request = JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(raw));
  check(['javascript-worker-file-r4','javascript-worker-file-source-view-v1'].includes(request.protocol_version) && request.projection_version === projection, 'VERSION_MISMATCH'); version=request.protocol_version;
  check(request.profile_id === (version==='javascript-worker-file-source-view-v1'?'JAVASCRIPT_SOURCE_VIEW_V1':'JAVASCRIPT_NATIVE_MONOLITH_V1_RC1') && ['SYNTAX_SMOKE', 'SEMANTIC'].includes(request.mode), 'PROFILE_MISMATCH');
  for (const [key, ceiling] of Object.entries(max)) check(Number.isSafeInteger(request.limits[key]) && request.limits[key] > 0 && request.limits[key] <= ceiling, 'INVALID_LIMIT');
  check(['EXTRACT', 'ANALYZE_UNIT'].includes(request.phase), 'INVALID_PHASE');
  const binding = artifactBinding(); check(binding === request.worker_binding_id, 'WORKER_BINDING_MISMATCH');
  check(new Set(request.units.map(u => u.unit_key)).size === request.units.length, 'DUPLICATE_UNIT');
  const limit = request.limits, counts = [], hash = (await import('node:crypto')).createHash('sha256');
  let bytes = 0, records = 0, inputBytes = raw.length, writeNs = 0;
  const timings = { startup_ms: Math.round(performance.now()), syntax_ms: 0, projection_ms: 0, observer_ms: 0, extraction_ms: 0, lexer_validations: 0, lexer_validation_us: 0 };
  fd = fs.openSync(path.join(job, 'result.jsonl'), 'wx');
  for (const unit of request.units) {
    // The owning host observes hash-verified completed-unit prefixes; silence is inconclusive.
    const blob = safe(unit.blob.path);
    check(fs.statSync(blob).size === unit.blob.byte_length && unit.blob.byte_length <= limit.job_bytes, 'BLOB_LENGTH');
    const data = fs.readFileSync(blob); inputBytes += data.length;
    const custody=unit.admitted_blob??unit.original_blob;
    if(unit.admitted_blob)check(version==='javascript-worker-file-source-view-v1'&&/^[0-9a-f]{64}$/.test(unit.view_binding),'VIEW_CUSTODY_BINDING');
    const originalPath = safe(custody.path);
    check(fs.statSync(originalPath).size === custody.byte_length && custody.byte_length <= limit.job_bytes, 'ORIGINAL_BLOB_LENGTH');
    const originalBytes = fs.readFileSync(originalPath); inputBytes += originalBytes.length;
    check(sha(originalBytes) === custody.sha256 && sha(originalBytes) === (unit.file_binding.admitted_sha256??unit.file_binding.original_sha256), 'ORIGINAL_BLOB_BINDING');
    const originalText = new TextDecoder('utf-8', { fatal: true }).decode(originalBytes);
    check(originalText.length === unit.file_binding.decoded_utf16_units && sha(Buffer.from(originalText)) === unit.file_binding.decoded_utf8_sha256, 'DECODED_FILE_BINDING');
    check(inputBytes <= limit.job_bytes && sha(data) === unit.blob.sha256, 'BLOB_HASH_OR_CAP');
    const source = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(data);
    check(source.length === unit.blob.utf16_length, 'BLOB_UTF16_LENGTH');
    const anchor = unit.accepted_anchor_map;
    check(anchor.region_id === unit.region_id, 'ACCEPTED_MAP_REGION');
    if(anchor.kind==='COMPOSITE') {
      let cursor=0;
      for(const s of anchor.segments) {
        check(s.virtual_start_utf16===cursor&&s.virtual_end_utf16>=cursor,'ACCEPTED_MAP_PARTITION');cursor=s.virtual_end_utf16;
        if(s.kind==='SOURCE')check(originalText.slice(s.decoded_start_utf16,s.decoded_end_utf16)===source.slice(s.virtual_start_utf16,s.virtual_end_utf16),'ACCEPTED_MAP_COPY');
        else check(s.kind==='SYNTHETIC'&&s.reason_code,'ACCEPTED_MAP_SYNTHETIC');
      }
      check(cursor===source.length,'ACCEPTED_MAP_GAP');
    } else check(anchor.kind === 'CONTIGUOUS' && originalText.slice(anchor.decoded_start_utf16, anchor.decoded_end_utf16) === source, 'ACCEPTED_MAP_MISMATCH');
    let count = 0, outcome = 'SYNTAX_OK', parseOutcome = 'NOT_ATTEMPTED';
    function emit(channel, record) {
      const line = Buffer.from(JSON.stringify({ unit_key: unit.unit_key, channel, record }) + '\n');
      check(line.length <= limit.record_bytes && bytes + inputBytes + line.length <= limit.job_bytes, 'OUTPUT_CAP');
      const before = performance.now(); fs.writeSync(fd, line); writeNs += Math.round((performance.now() - before) * 1e6);
      hash.update(line); bytes += line.length; count++; records++;
    }
    const ref = id => ({ host_ref: id });
    const evidence = (text, span, handle='syntax') => emit('EVIDENCE_BATCH', { record_kind: 'EVIDENCE', handle, value: {
      kind: 'SOURCE', description: text, input_ids: [ref(unit.file_id)], diagnostic_ids: [], requirement_refs: ['JSR-SRC-001', 'JSR-CON-001'],
      ...(span ? { span: { local_span: span }, raw_text: source.slice(span.start_utf16, span.end_utf16) } : {})
    } });
    const diagnostic = (message, code='JS-PARSE-ERROR', location={start_utf16:0,end_utf16:source.length}) => emit('DIAGNOSTIC_BATCH', { record_kind: 'DIAGNOSTIC', handle: 'diagnostic-' + count, value: {
      code, category: 'PARSE_RECOVERY', severity: 'ERROR', stage: request.phase === 'EXTRACT' ? 'CONTAINER' : 'PARSE',
      parameters: { message }, related_fact_ids: [], disposition: 'FILE_PARTIAL', requirement_refs: ['JSR-SRC-001', 'JSR-CON-001'], evidence_refs: [],
      context_id: ref(unit.context_id), location: { local_span: location },
      ...(request.phase === 'ANALYZE_UNIT' ? { region_id: ref(unit.region_id) } : {})
    } });
    if (request.phase === 'EXTRACT') {
      const t = performance.now();
      try {
        const result = extractContainer(source,unit.unit_key);
        timings.lexer_validations+=result.lexer_validations??0;timings.lexer_validation_us+=result.lexer_validation_us??0;
        for (const [ordinal, b] of result.blocks.entries()) {
          const admitted = b.admitted;
          const role = b.role;
          emit('BLOCK_OBSERVATION_BATCH', { observation_handle: 'block-' + ordinal, block_kind: role, start_utf16: b.start, end_utf16: b.end,
            source_order_ordinal: ordinal, basis: 'REGION_INVENTORY', extraction_disposition: admitted ? 'ADMITTED' : ['template','style'].includes(b.tag) ? 'OTHER_LANGUAGE' : 'UNSUPPORTED' });
          emit('REGION_BATCH', { record_kind: 'REGION_PROPOSAL', handle: 'region-' + ordinal, value: {
            file_id: ref(unit.file_id), container_kind: result.kind, language: admitted ? 'JAVASCRIPT' : b.tag === 'template' ? ({VUE:'VUE_TEMPLATE',EJS:'HTML',HTML:'HTML',PUG:'PUG',DUST:'DUST'}[result.kind] ?? 'OTHER') : b.tag === 'style' ? 'CSS' : 'OTHER',
            region_role: role, region_form: b.parts?'COMPOSITE':'CONTIGUOUS', ...(b.parts?{content_segments:b.parts.filter(p=>p.kind==='SOURCE'&&p.end>p.start).map(p=>({local_span:{start_utf16:p.start,end_utf16:p.end}}))}:{}), context_ids: admitted ? [ref(unit.context_id)] : [], admission: admitted ? 'INCLUDED' : 'DEFERRED',
            content_span: { local_span: { start_utf16: b.start, end_utf16: b.end } }, scope_decision_ids: [], diagnostic_ids: [], requirement_refs: ['JSR-SRC-001', 'JSR-CON-001'], extractor_binding: request.worker_binding_id
          } });
          if (admitted) {
            const {virtual,segments}=materialize(source,b);
            emit('MAP_BATCH', { record_kind: 'MAP_PROPOSAL', handle: 'map-' + ordinal, value: {
              file_id: ref(unit.file_id), region_ids: [{ local_ref: 'region-' + ordinal }], context_id: ref(unit.context_id), extractor_binding: request.worker_binding_id,
              virtual_text: virtual, virtual_utf16_length: virtual.length, virtual_text_sha256: sha(Buffer.from(virtual)),
              segments,
              synthetic_fact_policy: 'NEVER_PUBLISH_AS_AUTHORED', requirement_refs: ['JSR-SRC-001', 'JSR-CON-001']
            } });
          }
          evidence(result.kind+' block ' + role + '; reason='+(b.reason??'ORDINARY_VUE_READER')+'; disposition=' + (admitted ? 'ADMITTED' : 'NOT_ANALYZED'), { start_utf16: b.start, end_utf16: b.end }, 'block-evidence-' + ordinal);
        }
        if (result.duplicate) { outcome='PARTIAL'; diagnostic('Multiple ordinary script blocks retained in inventory', 'JS-VUE-DUPLICATE-SCRIPT'); }
        if (result.errors.length) { outcome='PARTIAL'; result.errors.forEach(e => diagnostic(String(typeof e === 'string' ? e : e.msg),'JS-CONTAINER-READER',{start_utf16:e.start??0,end_utf16:e.end??source.length})); }
      } catch (error) { outcome='PARSE_FAILED'; diagnostic(error.message); }
      timings.extraction_ms += Math.round(performance.now() - t);
    } else {
      let ast;
      const t = performance.now();
      try {
        ast = parse(source, options(unit.syntax_profile)); parseOutcome='PARSED_FULL';
        const closing=unit.accepted_anchor_map.segments?.filter(s=>s.reason_code==='FUNCTION_BODY_PREFIX_V1')??[];
        if(closing.length){
          check(closing.length===1,'VIEW_CLOSURE_COUNT');const c=closing[0];
          check(c.virtual_end_utf16===source.length&&source.slice(c.virtual_start_utf16)==='\n}','VIEW_CLOSURE_TEXT');
          const fn=ast.program.body.at(-1);
          check(ast.errors.length===0&&fn?.type==='FunctionDeclaration'&&fn.end===source.length&&fn.body.end===source.length&&fn.body.start<c.virtual_start_utf16&&fn.body.body.length>0&&fn.body.body.every(n=>n.end<=c.virtual_start_utf16),'VIEW_UNSUPPORTED_INCOMPLETE_PREFIX');
          let incomplete=false;try{parse(source.slice(0,c.virtual_start_utf16),options(unit.syntax_profile));}catch(e){incomplete=e.reasonCode==='UnexpectedToken'&&e.pos>=c.virtual_start_utf16-1;}
          check(incomplete,'VIEW_UNNECESSARY_OR_NON_EOF_CLOSURE');
        }
        // Babel recovery can retain an escaped reserved word/non-identifier as
        // an Identifier node. Its diagnostic is real, but no legal declaration
        // may be projected from that recovered unit. Other recovery stays intact.
        if(ast.errors.some(e=>['InvalidEscapedReservedWord','EscapedCharNotAnIdentifier','StrictWith'].includes(e.reasonCode))) {
          ast.errors.forEach(e=>diagnostic(e.message));ast=undefined;outcome='PARSE_FAILED';parseOutcome='PARSED_FAILED';
        }
      }
      catch (error) { outcome='PARSE_FAILED'; parseOutcome='PARSED_FAILED'; diagnostic(error.message); }
      timings.syntax_ms += Math.round(performance.now() - t);
      if (ast) {
        if (ast.errors.length) { outcome='PARSE_RECOVERED'; parseOutcome='PARSED_PARTIAL'; ast.errors.forEach(e => diagnostic(e.message)); }
        if (request.mode === 'SYNTAX_SMOKE') evidence('Selected Babel syntax smoke: requested goal=' + unit.syntax_profile.goal + '; JSX=' + unit.syntax_profile.jsx + '; statements=' + ast.program.body.length + '; recovery_errors=' + ast.errors.length, { start_utf16: 0, end_utf16: source.length });
        else {
          const result = project(ast, source, unit, emit);
          timings.projection_ms += result.projection_ms; timings.observer_ms += result.observer_ms;
          if (result.partial) outcome='PARTIAL'; else if (outcome==='SYNTAX_OK') outcome='PROJECTED';
        }
      }
    }
    counts.push({ unit_key: unit.unit_key, record_count: count, transport_outcome: 'COMPLETE', semantic_outcome: outcome, parse_outcome: parseOutcome });
    fs.appendFileSync(path.join(job, 'progress.jsonl'), JSON.stringify({ completed_units: counts.length, result_byte_length: bytes, result_sha256: hash.copy().digest('hex') }) + '\n');
  }
  fs.closeSync(fd); fd = undefined;
  fs.writeFileSync(path.join(job, 'completion.json'), JSON.stringify({ protocol_version: version, projection_version: projection, request_sha256: digest,
    phase: request.phase, worker_binding_id: binding, profile_id: request.profile_id, result_byte_length: bytes, result_sha256: hash.digest('hex'), record_count: records,
    units: counts, measurements: { ...timings, handoff_write_ns: writeNs, node_peak_rss_bytes: process.resourceUsage().maxRSS * 1024, source_bytes: inputBytes - raw.length, output_bytes: bytes } }), { flag: 'wx' });
} catch (error) {
  if (fd !== undefined) fs.closeSync(fd);
  process.stderr.write(String(error.stack ?? error.message).slice(0, 8192) + '\n'); process.exitCode = 1;
}
