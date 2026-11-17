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
- **Standard notation first.** Before adding syntax, check whether Malli,
  EQL or honeysql already spells it. Facts with no standard spelling become
  namespaced schema properties (`:lexicon/*`), never helper functions.
- **No domain names.** The library names no entity; the code that uses it
  declares its own.
- **Writes are never generated.** `row` encodes a change; the caller's
  named write applies it.

## Tests

`lexicon-test` (vocabulary, views, changes, values), `lexicon.conditions-test`
and `lexicon.guards-test` are pure, over the toy vocabulary in
`lexicon.toy`. Reload the changed namespaces with `:reload` before running
them. A failure in an unrelated namespace after many reloads is usually
stale REPL state; reload the test namespace fresh (`remove-ns`, then
`require`) before believing it.
