// Wira Kitar record hashing and Merkle tree.
// The same rules are implemented in verify.html, so anyone can check a record in a browser.
//
// Rules (version 1):
//   canonical(record) = JSON.stringify of the LEAF_FIELDS below, in this exact order
//                       weight_kg is a string with 3 decimals, scale_stable is true/false
//   leaf  = SHA-256( 0x00 || utf8(canonical) )
//   node  = SHA-256( 0x01 || left || right )
//   odd node at a level is carried up unchanged
//   root  = hex of the top node

const crypto = require('crypto');

const SCHEME = 'wira-kitar-merkle-v1';

const LEAF_FIELDS = [
  'record_id',      // visit_bag id
  'visit_id',
  'centre_id',
  'collector_ref',  // anonymised collector id, never name/phone/plate
  'material',
  'weight_kg',
  'weight_source',  // 'scale' or 'manual'
  'scale_raw',      // exact indicator line, '' for manual
  'scale_stable',
  'captured_at',    // ISO 8601 UTC
  'salt',           // random per record, stored in the dashboard, stops guessing
];

// Only on correction records. Added after the fields above, and only when present,
// so normal bags (and batches anchored before corrections existed) hash exactly as before.
const OPTIONAL_FIELDS = [
  'adjusts_record_id', // record_id of the original bag being corrected
  'reason_code',       // e.g. wrong_weight, wrong_material, duplicate
];

// Other record types (version 1). record_type comes first and is part of the fingerprint.
// Bags have no record_type (or "bag") and hash exactly as before.
const TYPE_FIELDS = {
  consent: ['record_type', 'record_id', 'collector_ref', 'notice_version', 'language', 'consent', 'age_confirmed', 'method', 'parts_acknowledged', 'created_at', 'salt'],
  qr_issue: ['record_type', 'record_id', 'collector_ref', 'issue_number', 'event', 'created_at', 'salt'],
  outbound: ['record_type', 'record_id', 'outbound_ref', 'centre_id', 'buyer_id', 'material', 'weight_kg', 'weight_source', 'ticket_no', 'date', 'salt'],
  // Outbound weighbill photographed by a driver. A correction is the same type with adjusts_record_id
  // (record_id ends -R1, -R2...). image_sha256 = SHA-256 of each photo, in photo order.
  weighbill: ['record_type', 'record_id', 'adjusts_record_id', 'centre_id', 'image_sha256', 'receipt_number', 'total_kg', 'status', 'date', 'salt'],
};
// Fields that may be left out of a typed record; they are then left out of the fingerprint too.
const TYPE_OPTIONAL = new Set(['adjusts_record_id']);
// Fields that may be null (kept as null in the fingerprint).
const NULLABLE = new Set(['total_kg']);
// Fields that default to '' when missing.
const EMPTY_DEFAULT = new Set(['ticket_no', 'receipt_number']);
const WEIGHBILL_STATUSES = new Set(['confirmed_by_driver', 'needs_review', 'reviewed', 'possible_duplicate', 'rejected']);
const BOOL_FIELDS = new Set(['scale_stable', 'consent', 'age_confirmed']);
const toBool = v => v === true || v === 'true' || v === 1 || v === '1';

function normaliseTyped(record) {
  const fields = TYPE_FIELDS[record.record_type];
  if (!fields) throw new Error(`Record ${record.record_id || '?'}: unknown record_type "${record.record_type}"`);
  const out = {};
  for (const f of fields) {
    let v = record[f];
    if (TYPE_OPTIONAL.has(f) && (v === undefined || v === null || v === '')) continue;
    if (NULLABLE.has(f) && (v === undefined || v === null || v === '')) { out[f] = null; continue; }
    if (v === undefined || v === null) {
      if (EMPTY_DEFAULT.has(f)) v = '';
      else throw new Error(`Record ${record.record_id || '?'} (${record.record_type}) is missing "${f}"`);
    }
    if (f === 'weight_kg' || f === 'total_kg') {
      const n = Number(v);
      if (!Number.isFinite(n)) throw new Error(`Record ${record.record_id}: bad ${f} "${v}"`);
      v = n.toFixed(3);
    } else if (f === 'image_sha256') {
      const list = Array.isArray(v) ? v : [v];
      if (!list.length || list.length > 3) throw new Error(`Record ${record.record_id}: image_sha256 needs 1 to 3 hashes`);
      v = list.map(h => {
        const x = String(h).toLowerCase();
        if (!/^[0-9a-f]{64}$/.test(x)) throw new Error(`Record ${record.record_id}: bad image hash "${h}"`);
        return x;
      });
    } else if (BOOL_FIELDS.has(f)) v = toBool(v);
    else v = String(v);
    out[f] = v;
  }
  if (out.record_type === 'weighbill' && !WEIGHBILL_STATUSES.has(out.status)) {
    throw new Error(`Record ${out.record_id}: unknown weighbill status "${out.status}"`);
  }
  if (out.salt.length < 16) throw new Error(`Record ${out.record_id}: salt must be at least 16 characters`);
  return out;
}

function normalise(record) {
  if (record.record_type !== undefined && record.record_type !== null && record.record_type !== '' && record.record_type !== 'bag') {
    return normaliseTyped(record);
  }
  const out = {};
  for (const f of LEAF_FIELDS) {
    let v = record[f];
    if (v === undefined || v === null) {
      if (f === 'scale_raw') v = '';
      else throw new Error(`Record ${record.record_id || '?'} is missing "${f}"`);
    }
    if (f === 'weight_kg') {
      const n = Number(v);
      if (!Number.isFinite(n)) throw new Error(`Record ${record.record_id}: bad weight_kg "${v}"`);
      v = n.toFixed(3);
    } else if (f === 'scale_stable') {
      v = v === true || v === 'true' || v === 1 || v === '1';
    } else {
      v = String(v);
    }
    out[f] = v;
  }
  for (const f of OPTIONAL_FIELDS) {
    const v = record[f];
    if (v !== undefined && v !== null && v !== '') out[f] = String(v);
  }
  if ((out.adjusts_record_id === undefined) !== (out.reason_code === undefined)) {
    throw new Error(`Record ${out.record_id}: a correction needs both adjusts_record_id and reason_code`);
  }
  if (out.salt.length < 16) throw new Error(`Record ${out.record_id}: salt must be at least 16 characters`);
  return out;
}

function canonical(record) {
  return JSON.stringify(normalise(record));
}

function sha256(...buffers) {
  const h = crypto.createHash('sha256');
  for (const b of buffers) h.update(b);
  return h.digest();
}

function leafHash(record) {
  return sha256(Buffer.from([0x00]), Buffer.from(canonical(record), 'utf8'));
}

function nodeHash(left, right) {
  return sha256(Buffer.from([0x01]), left, right);
}

// Returns { root: Buffer, levels: Buffer[][] }
function buildTree(leaves) {
  if (!leaves.length) throw new Error('No records to anchor');
  const levels = [leaves];
  while (levels[levels.length - 1].length > 1) {
    const cur = levels[levels.length - 1];
    const next = [];
    for (let i = 0; i < cur.length; i += 2) {
      next.push(i + 1 < cur.length ? nodeHash(cur[i], cur[i + 1]) : cur[i]);
    }
    levels.push(next);
  }
  return { root: levels[levels.length - 1][0], levels };
}

// Proof for leaf at index: list of { side: 'L'|'R', hash } (side = where the sibling sits)
function proofFor(levels, index) {
  const proof = [];
  let i = index;
  for (let l = 0; l < levels.length - 1; l++) {
    const level = levels[l];
    const isRight = i % 2 === 1;
    const sib = isRight ? i - 1 : i + 1;
    if (sib < level.length) {
      proof.push({ side: isRight ? 'L' : 'R', hash: level[sib].toString('hex') });
    }
    i = Math.floor(i / 2);
  }
  return proof;
}

function rootFromProof(leaf, proof) {
  let h = leaf;
  for (const step of proof) {
    const sib = Buffer.from(step.hash, 'hex');
    h = step.side === 'L' ? nodeHash(sib, h) : nodeHash(h, sib);
  }
  return h;
}

function randomSalt() {
  return crypto.randomBytes(16).toString('hex');
}

module.exports = { SCHEME, LEAF_FIELDS, OPTIONAL_FIELDS, TYPE_FIELDS, normalise, canonical, leafHash, buildTree, proofFor, rootFromProof, randomSalt };
