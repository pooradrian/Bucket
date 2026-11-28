/**
 * Golden fixture generator for the Kotlin prompt engine (milestone 4).
 * Runs the RN app's real PromptHandler/displacement code over a fixed case
 * matrix and writes inputs + outputs to $GOLDEN_OUT. Run via tools/golden/run.sh;
 * it is copied into the RN repo's __tests__ only for the duration of the run.
 *
 * Token counting is deliberately ceil(length / 4) for every text in 2.x
 * (decided 2026-11-15), so js-tiktoken is mocked to that rule here.
 */
jest.mock('js-tiktoken', () => ({
  encodingForModel: () => ({
    encode: (t: string) => new Array(Math.ceil(t.length / 4)),
  }),
}));
jest.mock('react-native-nitro-sqlite', () => ({ open: jest.fn() }));
jest.mock('@react-native-documents/picker', () => ({
  pick: jest.fn(),
  types: {},
  saveDocuments: jest.fn(),
  isKnownType: jest.fn(),
}));
jest.mock('react-native-keychain', () => ({
  getGenericPassword: jest.fn().mockResolvedValue({ password: 'sk-secret' }),
  setGenericPassword: jest.fn().mockResolvedValue(true),
  resetGenericPassword: jest.fn().mockResolvedValue(true),
  ACCESSIBLE: {},
}));
jest.mock('../src/Database', () => ({
  ...jest.requireActual('../src/Database'),
  getKV: jest.fn(),
  setKV: jest.fn(),
}));

import * as fs from 'fs';
import {
  estimateTokens,
  historyUsageRatio,
  buildPrompt,
  buildContinuePrompt,
  buildGroupPrompt,
  buildGroupContinuePrompt,
  buildQuickCharacterPrompt,
  historyWithoutLatestUserTurn,
  stripSpeakerNamePrefixes,
  DEFAULT_PROMPT_CONFIG,
  loadPromptConfig,
} from '../src/PromptHandler';
import type { PromptConfig } from '../src/PromptHandler';
import { applyDisplacements, parseDisplacements } from '../src/displacement';
import { getKV, setKV } from '../src/Database';
import type { Character } from '../src/CharacterEditor';
import type { ChatMessage } from '../src/useChat';

type Ch = Character;

function ch(
  id: string,
  name: string,
  more: Partial<Character> & { writingStyle?: string } = {},
): Ch {
  const { writingStyle, ...rest } = more;
  return {
    id,
    name,
    description: '',
    personality: '',
    scenario: '',
    initialMessage: '',
    exampleMessages: '',
    customFields: writingStyle !== undefined ? [{ id: 'writingStyle', value: writingStyle }] : [],
    lorebookIds: [],
    ...rest,
  };
}

const full = ch('c-full', 'Mira', {
  description: 'A tired detective in a rainy city',
  personality: 'Dry humor, observant',
  scenario: 'Her office, 2am',
  exampleMessages: '<START>\nMira: Sit.\n{{user}}: Thanks.',
  writingStyle: 'Short noir sentences',
});
const bare = ch('c-bare', 'Bob');
const uni = ch('c-uni', 'Élodie 猫', {
  description: 'Café owner — speaks softly 🐱',
  personality: 'warm',
});
const regexy = ch('c-rx', 'Dr. (K)*', { description: 'odd name' });
const withPersona = ch('c-p', 'Lyra', { description: 'bard', personaId: 'p1' });
const withNamelessPersona = ch('c-p2', 'Lyra2', { personaId: 'p2' });
const withMissingPersona = ch('c-p3', 'Lyra3', { personaId: 'nope' });
const emptyStyle = ch('c-es', 'Empty', { writingStyle: '' });

const personas = [
  { id: 'p1', name: 'Ami', description: 'A curious traveller' },
  { id: 'p2', name: '', description: 'Someone without a name' },
];

const qc = { id: 'qc-1', name: 'Viktor', description: 'a rival smuggler', personality: 'cold' };
const qc2 = { id: 'qc-2', name: 'Nell', description: '', personality: '' };

let ts = 1;
function msg(role: 'user' | 'assistant', content: string, extra: Partial<ChatMessage> = {}): ChatMessage {
  return { id: `m${ts}`, role, content, timestamp: ts++, ...extra };
}

const longText = 'x'.repeat(2400);
const history: ChatMessage[] = [
  msg('assistant', 'You again? Sit down.'),
  msg('user', 'Long day. *sighs*'),
  msg('assistant', '<think>She looks tired.</think>Coffee?', { characterId: 'c-full' }),
  msg('assistant', 'I want in.', { characterId: 'qc-1' }),
  msg('assistant', 'Me too.', { characterId: 'qc-2' }),
  msg('assistant', 'Ghost line.', { characterId: 'gone', speakerName: 'Old QC' }),
  msg('assistant', 'Nameless ghost.', { characterId: 'gone2' }),
  msg('user', 'Sure — black. 猫?'),
  msg('assistant', longText, { characterId: 'c-full' }),
  msg('user', 'what now'),
];

const groupMembers = [full, bare, uni];
const groupHistory: ChatMessage[] = [
  msg('user', 'Hello all'),
  msg('assistant', 'Hey.', { characterId: 'c-bare' }),
  msg('assistant', 'Bonjour 🐱', { characterId: 'c-uni' }),
  msg('assistant', 'Left the group.', { characterId: 'c-left', speakerName: 'Dex' }),
  msg('assistant', 'Unknown, no name.', { characterId: 'c-left2' }),
  msg('assistant', 'No id at all.'),
  msg('user', 'Mira?'),
];

const ALL_PLACEHOLDERS =
  'N=$CHARNAME$|D=$CHARDESC$|P=$CHARPERSONALITY$|W=$CHARWRITINGSTYLE$|S=$CHARSCENARIO$|E=$CHAREXAMPLES$\n' +
  'OLD P=$PERSONALITY$ W=$WRITINGSTYLE$ S=$SCENARIO$ E=$EXAMPLES$\n' +
  'QN=$QUICKCHARNAME$|QD=$QUICKCHARDESC$|QP=$QUICKCHARPERSONALITY$\n\n\n\n' +
  '$QUICKCHARBLOCK$\n\n$CHARBLOCK$\n\n\n$USRDESC$\n$LOREBOOK$\n$MEMORY$\n$GROUPINSTRUCTION$\n$NOTAPLACEHOLDER$ $CHARNAME$x$CHARNAME$';

function cfg(over: Partial<PromptConfig> = {}): PromptConfig {
  return { ...DEFAULT_PROMPT_CONFIG, personas, ...over };
}

const configs: Record<string, PromptConfig> = {
  default: cfg(),
  allPlaceholders: cfg({ prefix: ALL_PLACEHOLDERS, suffix: 'Suffix as $QUICKCHARNAME$ ($CHARNAME$).' }),
  emptySuffix: cfg({ prefix: '  \n\nOnly prefix $CHARNAME$\n\n\n\n', suffix: '' }),
  emptyBoth: cfg({ prefix: '', suffix: '   ' }),
  userDesc: cfg({ userDescription: 'Tall, quiet, likes rain' }),
  last3: cfg({ historyCutoffAmount: '3' }),
  last1: cfg({ historyCutoffAmount: '1' }),
  zero: cfg({ historyCutoffAmount: '0' }),
  empty: cfg({ historyCutoffAmount: '' }),
  nan: cfg({ historyCutoffAmount: 'abc' }),
  negative: cfg({ historyCutoffAmount: '-2' }),
  fraction: cfg({ historyCutoffAmount: '1.5' }),
  spaces: cfg({ historyCutoffAmount: ' 4 ' }),
  big: cfg({ historyCutoffAmount: '500' }),
  tokens20: cfg({ historyCutoffMode: 'tokens', historyCutoffAmount: '20' }),
  tokens700: cfg({ historyCutoffMode: 'tokens', historyCutoffAmount: '700' }),
  tokens5: cfg({ historyCutoffMode: 'tokens', historyCutoffAmount: '5' }),
  weirdMode: cfg({ historyCutoffMode: 'chars' as never, historyCutoffAmount: '12' }),
  qcPrompt: cfg({ quickCharacterPrompt: 'QC $QUICKCHARNAME$ of $CHARNAME$\n$QUICKCHARBLOCK$\n$CHARBLOCK$' }),
};

function messagesOut(m: { role: string; content: string }[]) {
  return m.map(x => ({ role: x.role, content: x.content }));
}

function cfgIn(c: PromptConfig) {
  return {
    prefix: c.prefix,
    suffix: c.suffix,
    quickCharacterPrompt: c.quickCharacterPrompt,
    userDescription: c.userDescription,
    personas: c.personas,
    historyCutoffMode: c.historyCutoffMode,
    historyCutoffAmount: c.historyCutoffAmount,
  };
}

function chIn(c: Ch) {
  return {
    id: c.id,
    name: c.name,
    description: c.description,
    personality: c.personality,
    scenario: c.scenario,
    exampleMessages: c.exampleMessages,
    customFields: c.customFields,
    personaId: c.personaId ?? null,
  };
}

function histIn(h: ChatMessage[]) {
  return h.map(m => ({
    id: m.id,
    role: m.role,
    content: m.content,
    characterId: m.characterId ?? null,
    speakerName: m.speakerName ?? null,
  }));
}

test('emit golden prompt fixtures', async () => {
  const cases: unknown[] = [];
  const singleChars = [full, bare, uni, regexy, withPersona, withNamelessPersona, withMissingPersona, emptyStyle];

  for (const [cfgName, c] of Object.entries(configs)) {
    for (const character of singleChars) {
      cases.push({
        kind: 'prompt', name: `prompt/${cfgName}/${character.id}`, config: cfgIn(c), character: chIn(character),
        userMessage: 'what now', history: histIn(history), lorebook: null, memory: null, qc: null, quickCharacters: [qc, qc2],
        expected: messagesOut(buildPrompt(character, 'what now', history, c, undefined, undefined, [qc, qc2])),
      });
    }
    cases.push({
      kind: 'prompt', name: `prompt/${cfgName}/lore+mem`, config: cfgIn(c), character: chIn(full),
      userMessage: 'u', history: histIn(history.slice(0, 4)), lorebook: 'Lore: the dock floods at night', memory: 'Memory: user hates sugar',
      qc: null, quickCharacters: [],
      expected: messagesOut(buildPrompt(full, 'u', history.slice(0, 4), c, 'Lore: the dock floods at night', undefined, [], 'Memory: user hates sugar')),
    });
    cases.push({
      kind: 'prompt', name: `prompt/${cfgName}/withQc`, config: cfgIn(c), character: chIn(full),
      userMessage: 'u', history: histIn(history), lorebook: null, memory: null, qc, quickCharacters: [qc, qc2],
      expected: messagesOut(buildPrompt(full, 'u', history, c, undefined, qc, [qc, qc2])),
    });
    cases.push({
      kind: 'continue', name: `continue/${cfgName}`, config: cfgIn(c), character: chIn(full),
      history: histIn(history), lorebook: 'L', memory: 'M', qc: null, quickCharacters: [qc],
      expected: messagesOut(buildContinuePrompt(full, history, c, 'L', undefined, [qc], 'M')),
    });
    cases.push({
      kind: 'continue', name: `continue/${cfgName}/qc`, config: cfgIn(c), character: chIn(full),
      history: histIn(history), lorebook: null, memory: null, qc: qc2, quickCharacters: [qc, qc2],
      expected: messagesOut(buildContinuePrompt(full, history, c, undefined, qc2, [qc, qc2])),
    });
    for (const sel of [full, uni]) {
      cases.push({
        kind: 'group', name: `group/${cfgName}/${sel.id}`, config: cfgIn(c), characters: groupMembers.map(chIn), selected: chIn(sel),
        userMessage: 'Mira?', history: histIn(groupHistory), lorebook: 'GL', memory: 'GM',
        expected: messagesOut(buildGroupPrompt(groupMembers, sel, 'Mira?', groupHistory, c, 'GL', 'GM')),
      });
      cases.push({
        kind: 'groupContinue', name: `groupContinue/${cfgName}/${sel.id}`, config: cfgIn(c), characters: groupMembers.map(chIn), selected: chIn(sel),
        history: histIn(groupHistory), memory: 'GM',
        expected: messagesOut(buildGroupContinuePrompt(groupMembers, sel, groupHistory, c, 'GM')),
      });
    }
    for (const cont of [false, true]) {
      for (const um of ['what now', 'not the last one']) {
        cases.push({
          kind: 'qc', name: `qc/${cfgName}/${cont}/${um}`, config: cfgIn(c), qc, character: chIn(full), userMessage: um,
          history: histIn(history), continueMode: cont, quickCharacters: [qc, qc2],
          expected: messagesOut(buildQuickCharacterPrompt(qc, full, um, history, c, cont, [qc, qc2])),
        });
      }
    }
  }

  // historyWithoutLatestUserTurn
  for (const [name, h, um] of [
    ['matches', history, 'what now'],
    ['different', history, 'other'],
    ['emptyMsg', history, ''],
    ['lastAssistant', history.slice(0, 9), 'what now'],
    ['empty', [], 'x'],
  ] as const) {
    cases.push({ kind: 'withoutLatest', name: `withoutLatest/${name}`, history: histIn([...h]), userMessage: um, expectedIds: historyWithoutLatestUserTurn([...h], um).map(m => m.id) });
  }

  // stripSpeakerNamePrefixes
  for (const [content, names] of [
    ['[Mira]: hello', ['Mira']],
    ['  [ Mira ]:   hello [Mira]: again', ['Mira']],
    ['[Viktor]: [Mira]: both', ['Mira', 'Viktor']],
    ['[Viktor]: [Mira]: both', ['Viktor', 'Mira']],
    ['[Dr. (K)*]: odd', ['Dr. (K)*']],
    ['[Dr. (K)*]: odd', ['Dr']],
    ['[Élodie 猫]: oui', ['Élodie 猫']],
    ['[mira]: case', ['Mira']],
    ['no prefix', ['Mira', null, undefined, '']],
    ['\n[Mira]:\nline', ['Mira']],
  ] as const) {
    cases.push({ kind: 'strip', name: `strip/${content}/${names.join(',')}`, content, names: names.map(n => n ?? null), expected: stripSpeakerNamePrefixes(content, [...names]) });
  }

  // token estimate (ceil(length/4) everywhere) + usage ratio
  for (const t of ['', 'a', 'abcd', 'abcde', 'Élodie 猫 🐱', '🐱🐱🐱', 'x'.repeat(2000), 'x'.repeat(2001)]) {
    cases.push({ kind: 'tokens', name: `tokens/${t.length}`, text: t, expected: estimateTokens(t) });
  }
  for (const [mode, amount] of [['messages', 4], ['messages', 0], ['tokens', 100], ['tokens', 1], ['tokens', -3], ['messages', 50]] as const) {
    cases.push({
      kind: 'usage', name: `usage/${mode}/${amount}`, history: histIn(history), mode, amount,
      expected: historyUsageRatio(history, mode, amount),
    });
  }

  // word displacements
  const rulesets = [
    'very\nreally => truly\nsmirk => grin ~ smile ~ beam // comment\nshe <=> he\n// full comment\n=> nothing\n  \nsighs =>\nfoo<=>\nUH\n a => b => c',
    'café => coffee\n猫 => cat\nÉlodie <=> Elodie\nnaïve',
    'x.y => DOT\n(paren) => P\n-dash => D\nwhat? => Q',
  ];
  const texts = [
    'She smirks. She smirks again, a very smirk smirk. Really? REALLY he said. She sighs.',
    'He and she and HE and She; shepherd heels. smirk_smirk smirk-smirk 3smirk smirk3',
    'Le café du 猫 — Élodie meets elodie; naïve naïveté NAÏVE',
    'x.y xzy (paren) a(paren) -dash a-dash what? what?! a => b => c',
    '',
  ];
  for (const [ri, raw] of rulesets.entries()) {
    const rules = parseDisplacements(raw);
    for (const [ti, text] of texts.entries()) {
      for (const seed of [0, 1, 123456789, 2147483646]) {
        cases.push({ kind: 'displace', name: `displace/${ri}/${ti}/${seed}`, raw, text, seed, rules, expected: applyDisplacements(text, rules, seed) });
      }
    }
  }

  // loadPromptConfig (migrations + provider resolution)
  const LEGACY_DEFAULT_PREFIX = 'You are a roleplay companion.\n$USRDESC$\n$GROUPINSTRUCTION$\n\n$CHARBLOCK$\n\n$LOREBOOK$';
  const stores: Record<string, Record<string, string | null>> = {
    nothing: {},
    nothingWithActive: { activeProvider: 'prov1', providers: JSON.stringify([{ id: 'prov1', name: 'P', url: 'http://h/v1/chat/completions' }]) },
    plain: { promptConfig: JSON.stringify({ model: 'm', temperature: 0.7, extraBody: '{"a":1}', modelPresets: [{ id: 'mp', model: 'm', prefix: 'p', suffix: 's', temperature: '1' }] }), promptConfigMigrated: '1' },
    legacyDefaultPrefix: { promptConfig: JSON.stringify({ prefix: LEGACY_DEFAULT_PREFIX, suffix: 'Now write the next message as the assistant.' }), promptConfigMigrated: '1' },
    legacyBarePrefix: { promptConfig: JSON.stringify({ prefix: 'You are a roleplay companion.' }), promptConfigMigrated: '1' },
    oldQcNotMigrated: { promptConfig: JSON.stringify({ quickCharacterPrompt: 'Be $CHARNAME$ with $PERSONALITY$ always' }) },
    oldQcAlreadyMigrated: { promptConfig: JSON.stringify({ quickCharacterPrompt: 'Be $CHARNAME$ with $PERSONALITY$ always' }), promptConfigMigrated: '1' },
    legacyQcDefault: {
      promptConfig: JSON.stringify({
        quickCharacterPrompt: 'You are roleplaying as $CHARNAME$.\n\nWrite this reply as $CHARNAME$ and nobody else:\n- $CHARNAME$ is a persona of the base character described below. The base character is context only, never write as them.\n- Do not imitate, continue or switch to any other character\'s voice, no matter who spoke earlier in the conversation.\n- Do not write dialogue, actions or thoughts for the user.\n- Stay in $CHARNAME$\'s personality and voice from the first word to the last.',
      }),
    },
    corruptedQc: { promptConfig: JSON.stringify({ quickCharacterPrompt: 'X\n- $QUICKCHARNAME$ is a persona of $QUICKCHARNAME$, the base' }), promptConfigMigrated: '1' },
    corruptedQcUnmigrated: { promptConfig: JSON.stringify({ quickCharacterPrompt: 'X\n- $QUICKCHARNAME$ is a quick character of $QUICKCHARNAME$, the base' }) },
    providerFromConfig: {
      promptConfig: JSON.stringify({ providerId: 'prov2' }), promptConfigMigrated: '1', activeProvider: 'prov1',
      providers: JSON.stringify([{ id: 'prov1', name: 'P', url: 'http://one' }, { id: 'prov2', name: 'Q', url: 'http://two' }]),
    },
    providerMissing: { promptConfig: JSON.stringify({ providerId: 'ghost' }), promptConfigMigrated: '1' },
    badJson: { promptConfig: '{nope', activeProvider: 'prov1', providers: JSON.stringify([{ id: 'prov1', name: 'P', url: 'http://one' }]) },
  };
  for (const [name, store] of Object.entries(stores)) {
    const kv: Record<string, string | null> = { ...store };
    (getKV as jest.Mock).mockImplementation((k: string) => kv[k] ?? null);
    const writes: [string, string][] = [];
    (setKV as jest.Mock).mockImplementation((k: string, v: string) => { writes.push([k, v]); kv[k] = v; });
    const loaded = await loadPromptConfig();
    cases.push({ kind: 'loadConfig', name: `loadConfig/${name}`, store, expected: loaded, writes });
  }

  fs.writeFileSync(process.env.GOLDEN_OUT as string, JSON.stringify({ generatedFrom: 'Bucket RN src/PromptHandler.ts + src/displacement.ts', cases }));
  expect(cases.length).toBeGreaterThan(100);
});
