# Working on Lexicon

Read `README.md` first; it states the principles a change is judged
against. Record a decision in `DECISIONS.md` and an unresolved question in
`OPEN-QUESTIONS.md` in the same change that raises it.

## Rules

- **No storage.** No table, column, SQL or json fact. How a store
  represents a value is the store's to undo. If a change seems to need a
  storage word, what it needs is a fact a store can read off a view or the
  vocabulary as data.
- **No requires beyond Malli**, and no store named.
- **The core requires nothing above it.** `lexicon.core` requires only
  `malli.core`. Changes, codecs, conditions and guards are store-facing
  and written on top; `lexicon.layering-test` holds the direction. What
  the core carries for them (a view's `:where`, a decision) it carries as
  data and never interprets.
- **Both platforms.** Every namespace loads and every test passes on JVM
  Clojure and on babashka, against the oldest Malli in `deps.edn`. No
  host interop in `src/`.
- **Standard notation first.** Before adding syntax, check whether Malli,
  EQL or honeysql already spells it. Facts with no standard spelling become
  namespaced schema properties (`:lexicon/*`), never helper functions.
- **Readable from source.** A declaration is a literal form a tool can
  read without loading the code. Do not add a way to declare something
  that only running code reveals.
- **No domain names.** The library names no entity; the code that uses it
  declares its own. Examples use the toy vocabulary of the tests.
- **No knowledge of code.** Aggregates, contexts and context maps are
  derived by a tool that reads the code too (see DECISIONS.md, 2026-11-17).
- **Writes are never generated.** `codecs/encoder` encodes a change; the
  caller's named write applies it.

## Tests

One test namespace per source namespace, plus `lexicon.value-shapes-test`
and `lexicon.layering-test`; all pure, over the toy vocabulary in
`lexicon.toy`. Run both before believing a change:

```
clojure -M:test              # JVM Clojure, oldest supported Malli
clojure -M:malli-new:test    # JVM Clojure, newest Malli tested
bb test                      # babashka
```

A new test namespace is listed in `lexicon.test-runner`.

## Version control

Jujutsu only (`jj`), never plain git. One described change per logical
step: `jj desc -m "type(scope): summary"`, then `jj new`.
