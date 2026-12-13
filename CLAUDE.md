# Working on Lexicon

Read `README.md` first; it states the principles a change is judged
against. Record a decision in `DECISIONS.md` and an unresolved question in
`OPEN-QUESTIONS.md` in the same change that raises it.

## Rules

- **Declares, never evaluates.** The library checks declarations and
  reads them back as data. It reads no value, decides no condition,
  encodes nothing and writes nothing. A change that needs any of that
  belongs to a layer built on the vocabulary, outside the library: in
  `verdict/` (below), or outside this repository.
- **Verdict is beside the library, never in it.** `verdict/` evaluates
  what Lexicon declares: conditions, operations, invariants and the checks
  that hold a system to them. It is its own module, with its own `deps.edn`
  and `bb.edn`, and namespaces `verdict.*`. Nothing under `src/lexicon`
  requires it (`lexicon.layering-test`). It is kept here while it is an
  experiment (DECISIONS.md, 2026-12-13). Its own rules are those below,
  except that it evaluates.
- **No storage.** No table, column, SQL or json fact.
- **The core is one namespace with one require.** `lexicon.core` is the
  library and requires only `malli.core`. `lexicon.install` is the one
  place a global is touched (Malli's default registry); the core never
  requires it. `lexicon.layering-test` holds both.
- **A carried condition stays opaque.** A view keeps a `:where` and a
  decision's condition as written. Do not validate, normalize or
  interpret one here.
- **Both platforms.** Every namespace loads and every test passes on JVM
  Clojure and on babashka, against the oldest Malli in `deps.edn`. No
  host interop in `src/`.
- **Standard notation first.** Before adding syntax, check whether Malli
  or EQL already spells it. Facts with no standard spelling become
  namespaced schema properties (`:lexicon/*`), never helper functions.
- **Readable from source.** A declaration is a literal form a tool can
  read without loading the code. Do not add a way to declare something
  that only running code reveals.
- **No domain names.** The library names no entity; the code that uses it
  declares its own. Examples use the toy vocabulary of the tests.
- **No knowledge of code.** Aggregates, contexts and context maps are not
  declared here (see DECISIONS.md, 2026-11-17).

## Tests

`lexicon.core-test`, `lexicon.value-shapes-test` and
`lexicon.layering-test`; all pure, over the toy vocabulary in
`lexicon.toy`. Run both before believing a change:

```
clojure -M:test              # JVM Clojure, oldest supported Malli
clojure -M:malli-new:test    # JVM Clojure, newest Malli tested
bb test                      # babashka
```

A new test namespace is listed in `lexicon.test-runner`.

Verdict's own, from `verdict/`, against both Mallis and babashka; a new one
is listed in `verdict.test-runner`:

```
cd verdict
clojure -M:test
clojure -M:malli-new:test
bb test
```

## Version control

Jujutsu only (`jj`), never plain git. One described change per logical
step: `jj desc -m "type(scope): summary"`, then `jj new`.
