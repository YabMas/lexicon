(ns verdict.render
  "Pages, in markdown, read off a domain's declarations and what a run of it
   counted. Every requirement, invariant, consequence and obligation is
   introduced by its one-sentence `:doc`; its condition follows as code for
   whoever wants it, and every counter is explained beside its table.

     (entity-page spec :order)        one entity whole: what is known, its life,
                                      what it requires, what can be done to it,
                                      what follows, what is owed, what holds
     (actor-page spec :warehouse)     one actor whole: what it sees and may do,
                                      what it owes, what it promises
     (run-page spec result)           what a `verdict.check/run` counted and
                                      what it never reached
     (scenario-page spec)             every scenario, run

   Pass a run's `result` to the entity and actor pages to add its counters."
  (:require
   [clojure.string :as str]
   [verdict.check :as check]
   [verdict.model :as m]))

;; ── text ────────────────────────────────────────────────────────────────────

(defn- nm [x] (cond (keyword? x) (if (namespace x) (str (namespace x) "/" (name x)) (name x)) (symbol? x) (str x) :else (pr-str x)))
(defn- code [x] (str "`" (if (string? x) x (pr-str x)) "`"))
(defn- noun [k] (str/replace (name k) "-" " "))
(defn- a-noun [k] (let [n (noun k)] (str (if (#{\a \e \i \o \u} (first n)) "an " "a ") n)))

(defn table
  "A markdown table."
  [header rows]
  (str/join "\n" (concat [(str "| " (str/join " | " header) " |")
                          (str "|" (str/join "|" (repeat (count header) "---")) "|")]
                         (for [r rows] (str "| " (str/join " | " (map #(str/replace (str %) "|" "\\|") r)) " |")))))

(defn clauses
  "A condition as text: its clauses joined with ∧, or `always`."
  [cls]
  (if (empty? cls) "always" (str/join " ∧ " (map code cls))))

(defn move
  "A move as text."
  [mv]
  (str/join "; " (for [[f t] (m/move-pairs mv)]
                   (str (if (set? f) (str/join "/" (map nm (sort-by pr-str f))) (nm f)) " → " (nm t)))))

(defn trigger
  "A consequence's trigger as text."
  [[kind & args]]
  (case kind
    :completed (str "when " (nm (first args)) " is done" (when (seq (second args)) (str " " (code (second args)))))
    :becomes (let [[e a st] args] (str "when " e "'s " (name a) " becomes "
                                       (if (set? st) (str/join " or " (map nm (sort-by pr-str st))) (nm st))))
    :passes (let [[e a] args] (str "when the clock passes " e "'s " (name a)))
    :created (let [[e k] args] (str "when a " (noun k) " " e " is created"))
    (pr-str (cons kind args))))

(defn- by-text [by] (if (set? by) (str/join " or " (map nm (sort by))) (nm by)))

(defn- effects-text [moves effects]
  (concat (for [[e am] moves, [a mv] am] (str e "'s " (name a) ": " (move mv)))
          (map code effects)))

;; ── blocks ──────────────────────────────────────────────────────────────────

(defn- requirement-line [ix [r & args]]
  (if-let [{:keys [doc refusal all]} (get-in ix [:requirements r])]
    (if all
      (str doc " — " (str/join "; " (for [g all :let [x (get-in ix [:requirements g])]] (str (:doc x) " (" (code (:refusal x)) ")"))))
      (str doc " (" (code refusal) ")"))
    (code (cons r args))))

(defn consequences-of
  "The consequences action `an` may set off: those it triggers itself, and
   those triggered by a state it moves into or an entity it creates."
  [ix an]
  (let [a (m/action-of ix an)
        moved (set (for [v (m/variants a), [_ am] (:moves v), [attr mv] am, [_ t] (m/move-pairs mv)] [attr t]))
        created (set (for [v (m/variants a), e (tree-seq coll? seq (:effects v))
                           :when (and (vector? e) (= :create (first e)))]
                       (nth e 2)))]
    (for [c (:consequences ix)
          :let [[kind x y z] (:when c)]
          :when (case kind
                  :completed (= x an)
                  :becomes (some (fn [[attr t]] (and (= attr y) (if (set? z) (contains? z t) (= z t)))) moved)
                  :created (contains? created y)
                  false)]
      c)))

(defn action-block
  "An action: its doc, who takes it, what it names, what it requires (in the
   order the system refuses), its named outcomes, what it does, what follows."
  [ix an]
  (let [a (m/action-of ix an)
        cs (consequences-of ix an)]
    (str/join "\n"
              (remove nil?
                      [(str "#### " (nm an) " — " (:doc a))
                       (str "- by: " (by-text (:by a)))
                       (when (seq (:input a))
                         (str "- names: " (str/join ", " (for [[k _ [tag x]] (:input a)]
                                                           (str (name k) (case tag
                                                                           :mint (str " (a new " (noun x) ")")
                                                                           :ref (str " (" (a-noun x) ")")
                                                                           :maybe-ref (str " (" (a-noun x) ", or none)")
                                                                           :refs (str " (" (noun x) "s)")
                                                                           :pairs (str " (pairs of " (noun x) "s)")
                                                                           :one-of (str " (" (a-noun x) " held)")
                                                                           ""))))))
                       (when (seq (:where a)) (str "- where: " (clauses (:where a))))
                       (when (seq (:requires a))
                         (str "- requires, in order:\n" (str/join "\n" (map #(str "  - " (requirement-line ix %)) (:requires a)))))
                       (when (:cases a)
                         (str "- its outcomes, the first that applies:\n"
                              (str/join "\n" (for [c (:cases a)]
                                               (str "  - **" (:case c) "**"
                                                    (when (seq (:requires c)) (str " — requires " (str/join "; " (map #(requirement-line ix %) (:requires c)))))
                                                    (let [does (effects-text (:moves c) (:effects c))]
                                                      (when (seq does) (str ": " (str/join "; " does)))))))
                              (when (:refusal a) (str "\n  - otherwise it is refused (" (code (:refusal a)) ")"))))
                       (let [does (effects-text (:moves a) (:effects a))]
                         (when (seq does) (str "- does: " (str/join "; " does))))
                       (when-let [p (get-in ix [:promises an])]
                         (str "- " (nm (:actor p)) " promises: " (:doc p) " " (clauses (:holds p))))
                       (when (seq cs)
                         (str "- then, in the same step:\n" (str/join "\n" (map #(str "  - " (:doc %)) cs))))]))))

(defn consequence-block [c]
  (str "- **" (:doc c) "**\n  - " (trigger (:when c))
       (when (:order c) (str " (order " (:order c) ")"))
       (when (seq (:where c)) (str ", for each " (clauses (:where c))))
       "\n  - then: " (str/join "; " (effects-text (:moves c) (:then c)))))

(defn obligation-block [o]
  (str "- **" (:doc o) "**\n  - owed by " (nm (:actor o)) " whenever " (clauses (:whenever o))
       "\n  - discharged by " (str/join " or " (for [[an input] (:owes o)] (str (nm an) " " (code input))))))

(defn invariant-block [inv]
  (str "- **" (:doc inv) "**" (when (:system inv) (str " The system calls a breach " (code (:system inv)) "."))
       (when-not (:multiplicity inv) (str "\n  - broken when: " (clauses (drop 1 (:where inv)))))))

;; ── counters ────────────────────────────────────────────────────────────────

(def obligation-legend
  "**owed**: how often it began to hold. **discharged**: how often it stopped holding because its actor took one of the actions it names. **dropped**: how often it stopped holding any other way. **blocked**: steps at whose end it held and none of its actions was admitted. **outstanding**: holding when a case ended.")

(defn obligation-table [ix stats names]
  (table ["obligation" "owed" "discharged" "dropped" "blocked" "outstanding"]
         (for [n names
               :let [o (some #(when (= n (:name %)) %) (:obligations ix)) x (get-in stats [:obligations n])]]
           [(:doc o) (:owed x 0) (:discharged x 0) (:dropped x 0) (:blocked x 0) (:outstanding x 0)])))

(def consequence-legend
  "**triggered**: how often its trigger happened. **fired**: the bindings its `:where` found when it did; a consequence triggered and never fired is vacuous. **agreed**: steps it fired in whose world the system agreed with.")

(defn consequence-table [ix stats names]
  (table ["consequence" "triggered" "fired" "agreed"]
         (for [n names :let [c (some #(when (= n (:name %)) %) (:consequences ix)) x (get-in stats [:consequences n])]]
           [(:doc c) (:triggered x 0) (if (and (pos? (:triggered x 0)) (zero? (:fired x 0))) "**0 — vacuous**" (:fired x 0))
            (:steps-fired-agreed x 0)])))

(def requirement-legend
  "**checked**: steps it was decided in. **refused**: steps it did not hold in. **sole**: steps it was the only check that failed. **system agreed**: refusals the system gave its reason for.")

(defn requirement-table [ix stats names]
  (table ["requirement" "reason" "checked" "refused" "sole" "system agreed"]
         (for [n names :let [r (get-in ix [:requirements n]) x (get-in stats [:requirements n])]
               :when (:holds r)]
           [(:doc r) (code (:refusal r)) (:checked x 0) (:refused x 0) (:sole x 0) (:system-agreed x 0)])))

(defn action-table [ix stats names]
  (table ["action" "drawn" "admitted" "refused" "the system's reasons"]
         (for [a names :let [x (get-in stats [:actions a])]]
           [(code a) (:drawn x 0) (:admitted x 0) (:refused x 0)
            (str/join ", " (for [[r n] (sort-by (comp - val) (:reasons x))] (str (if r (name r) "—") " " n)))])))

(defn edge-table
  "Each lifecycle edge of `attrs`: who may take it, and how often a run did."
  [ix stats attrs]
  (let [taken (reduce (fn [acc [[a f t _] n]] (update acc [a f t] (fnil + 0) n)) {} (:edges stats))]
    (table ["edge" "taken by" "taken"]
           (for [{:keys [attribute from to taken-by self?]} (m/edge-report ix)
                 :when (contains? (set attrs) attribute)]
             [(str (nm from) " → " (nm to) (when self? " (stays)"))
              (if (seq taken-by) (str/join ", " (map nm taken-by)) "**nothing**")
              (get taken [attribute from to] 0)]))))

;; ── pages ───────────────────────────────────────────────────────────────────

(defn- of-kind [kind xs] (filter #(= kind (:entity %)) xs))

(defn entity-page
  "Entity `kind` whole, with the counters of run `result` when given."
  ([s kind] (entity-page s kind nil))
  ([s kind result]
   (let [ix (check/index-of s)
         d (:domain ix)
         e (get-in d [:vocabulary :entities kind])
         stats (:stats result)
         actions (for [a (:actions d) :when (= kind (:entity a))] (:name a))
         lifecycled (for [a (:attributes e) :when (:lifecycle a)] a)]
     (str "# " (str/capitalize (noun kind)) "\n\n"
          (when (:doc e) (str (:doc e) "\n\n"))
          "## What is known about it\n\n"
          (table ["attribute" "meaning" "values" "how many"]
                 (for [a (:attributes e)]
                   [(code (:key a)) (or (get-in a [:properties :doc]) "")
                    (cond (#{:ref :refs} (:kind a)) (str "→ " (noun (:to a)) (when (= :refs (:kind a)) " (several)"))
                          (= :many (:kind a)) (str "← " (noun (:to a)) "s, by " (code (:join a)))
                          (:query a) (str "derived by " (code (:query a)))
                          (:embeds a) (str "a value: " (str/join ", " (map noun (:embeds a))))
                          (:lifecycle a) (str/join " · " (map nm (rest (:schema a))))
                          :else (code (:schema a)))
                    (str/join "; " (remove nil? [(when-let [[lo hi] (:card a)] (str lo ".." (nm hi)))
                                                 (when-let [[lo hi] (:inverse a)] (str "each held by " lo ".." (nm hi)))
                                                 (when (:while a) (str "while " (clauses (:while a))))]))]))
          (when (seq lifecycled)
            (str "\n\n## Its life\n\n"
                 (str/join "\n\n" (for [a lifecycled :let [lc (:lifecycle a)]]
                                    (str "**" (name (:key a)) "**" (when (:doc lc) (str " — " (:doc lc))) ". Starts "
                                         (str/join " or " (map nm (sort-by pr-str (:initial lc))))
                                         (when (seq (:terminal lc)) (str "; ends " (str/join " or " (map nm (sort-by pr-str (:terminal lc))))))
                                         ".\n\n" (edge-table ix stats [(:key a)]))))))
          (when-let [rs (seq (of-kind kind (:requirements d)))]
            (str "\n\n## What it requires\n\n"
                 (str/join "\n" (for [r rs]
                                  (str "- **" (:doc r) "** " (if (:all r) (str "All of: " (str/join ", " (map nm (:all r))) ".")
                                                                (str "Refused as " (code (:refusal r)) ": " (clauses (:holds r)))))))
                 (when stats (str "\n\n" requirement-legend "\n\n" (requirement-table ix stats (map :name rs))))))
          (when (seq actions)
            (str "\n\n## What can be done to it\n\n"
                 (str/join "\n\n" (map #(action-block ix %) actions))
                 (when stats (str "\n\n" (action-table ix stats actions)))))
          (when-let [cs (seq (of-kind kind (:consequences d)))]
            (str "\n\n## What follows from what happens to it\n\n"
                 (str/join "\n" (map consequence-block cs))
                 (when stats (str "\n\n" consequence-legend "\n\n" (consequence-table ix stats (map :name cs))))))
          (when-let [os (seq (of-kind kind (:obligations d)))]
            (str "\n\n## What is owed because of it\n\n"
                 (str/join "\n" (map obligation-block os))
                 (when stats (str "\n\n" obligation-legend "\n\n" (obligation-table ix stats (map :name os))))))
          (let [invs (filter #(= kind (:about %)) (:invariants ix))]
            (when (seq invs)
              (str "\n\n## What always holds\n\n" (str/join "\n" (map invariant-block invs)))))
          "\n"))))

(defn actor-page
  "Actor `actor` whole, with the counters of run `result` when given."
  ([s actor] (actor-page s actor nil))
  ([s actor result]
   (let [ix (check/index-of s)
         d (:domain ix)
         ac (some #(when (= actor (:name %)) %) (:actors d))
         may (for [an (:action-order ix) :let [by (:by (m/action-of ix an))]
                   :when (if (set? by) (contains? by actor) (= by actor))]
               an)
         owes (filter #(= actor (:actor %)) (:obligations ix))
         stats (:stats result)]
     (str "# " (str/capitalize (noun actor)) "\n\n"
          (when (:doc ac) (str (:doc ac) "\n\n"))
          (when (seq (:sees ac))
            (str "## What it sees\n\n"
                 (str/join "\n" (for [v (:sees ac)]
                                  (str "- " (code v) ": " (str/join ", " (map code (get-in d [:views v :attributes]))))))
                 "\n\n"))
          "## What it may do\n\n"
          (if (seq may) (str/join "\n\n" (map #(action-block ix %) may)) "Nothing.")
          (when stats (str "\n\n" (action-table ix stats may)))
          (when (seq owes)
            (str "\n\n## What it owes\n\n" (str/join "\n" (map obligation-block owes))
                 (when stats (str "\n\n" obligation-legend "\n\n" (obligation-table ix stats (map :name owes))))))
          (when (seq (:assumes ac))
            (str "\n\n## What it promises\n\nThe system does not check these; verdict never draws a step that breaks one, and counts how often the system admitted a step it should have been spared.\n\n"
                 (str/join "\n" (for [[an p] (:assumes ac)] (str "- **" (nm an) "**: " (:doc p) " " (clauses (:holds p)))))
                 (when stats
                   (str "\n\n" (table ["action" "admitted" "promise held" "promise broken"]
                                      (for [[an _] (:assumes ac) :let [x (get-in stats [:promises an])]]
                                        [(code an) (:admitted x 0) (:held x 0) (:broken x 0)]))))))
          "\n"))))

(defn run-page
  "What run `result` (`verdict.check/run`) counted, and what it never reached."
  [s result]
  (let [ix (check/index-of s)
        stats (:stats result)
        cov (check/coverage s result)]
    (str "# A run\n\n"
         (:cases result) " cases, " (:steps result) " steps, " (:admitted result) " admitted. "
         (if (seq (:failures result))
           (str "**" (count (:failures result)) " distinct failure(s):**\n\n"
                (str/join "\n\n" (for [{:keys [failure shrunk]} (:failures result)]
                                   (str "- " (code (check/signature failure)) ", shrunk to " (count shrunk) " step(s):\n"
                                        (str/join "\n" (for [[i st] (map-indexed vector shrunk)]
                                                         (str "  " (inc i) ". " (nm (:action st)) " " (code (:input st)))))))))
           "No check failed.")
         "\n\n## Actions\n\n" (action-table ix stats (:action-order ix))
         "\n\n## Requirements\n\n" requirement-legend "\n\n"
         (requirement-table ix stats (sort-by str (keys (:requirements ix))))
         (when (seq (:consequences ix))
           (str "\n\n## Consequences\n\n" consequence-legend "\n\n" (consequence-table ix stats (map :name (:consequences ix)))))
         (when (seq (:obligations ix))
           (str "\n\n## Obligations\n\n" obligation-legend "\n\n" (obligation-table ix stats (map :name (:obligations ix)))))
         "\n\n## Lifecycle edges\n\n" (edge-table ix stats (keys (:lifecycles ix)))
         "\n\n## Never reached\n\n"
         (let [rows (for [[k v] (sort-by key cov) :when (seq v)] [(str/replace (name k) "-" " ") (str/join ", " (map pr-str v))])]
           (if (seq rows) (table ["what" "which"] rows) "Everything was reached."))
         "\n")))

(defn scenario-page
  "Every scenario of the domain, run on the system with the model beside it."
  [s]
  (str "# Scenarios\n\n"
       (str/join "\n\n"
                 (for [r (check/scenarios s)]
                   (str "## " (:name r) " — " (if (:ok? r) "held" "**did not hold**") "\n\n"
                        (str/join "\n" (for [[i st] (map-indexed vector (:steps r))]
                                         (str (inc i) ". " (nm (:action st)) " " (code (:input st)) " — "
                                              (if (:admitted? st) "admitted" (str "refused " (code (:reason st))))
                                              (when-not (:ok? st) (str " **expected " (pr-str (:expected st))
                                                                       (when (seq (:failures st)) (str "; " (pr-str (mapv check/signature (:failures st)))))
                                                                       "**")))))
                        "\n\nThen: "
                        (str/join "; " (for [t (:then r)] (str (clauses (:then t)) (if (:holds? t) " ✓" " **✗**")))))))
       "\n"))
