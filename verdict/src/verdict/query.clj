(ns verdict.query
  "The condition language: a Datalog subset (Datomic's notation) over a WORLD,
   `{kind {id {attribute value}}}`, read as [entity attribute value] facts. The
   exact supported forms are listed in verdict/README.md; in short:

     [e a v]                       a data pattern; `a` is a constant attribute, `e`/`v` a variable,
                                   `_` or a constant. The attribute's namespace names the entity kind.
                                   An `e` bound to a MAP (an embedded value) is read from directly.
                                   A collection value is one fact per element; nil is no fact.
     [(pred x ..)]                 a builtin predicate over bound variables and constants
     [(fn x ..) ?out]              a builtin function, its result bound to (or compared with) ?out
     (not c ..)  (not-join [?v ..] c ..)
     (or c ..)   (or-join [?v ..] c ..)   (and c ..) inside an `or`
     (rule-name x ..)              a named rule (Datomic-style definitions; several heads = or)

   Clauses run left to right. A predicate needs its variables bound where it stands; `not` reads
   the bindings at its position, and variables first met inside it are local to it. Rules may not
   be recursive (checked by `rule-problems`). Declarations are data: nothing here evaluates code
   other than the builtins in `builtins`.

   The namespace of an attribute is the kind of entity it lives on. nil is no fact; a collection
   value is one fact per element; a map value is an embedded value, read directly when a
   pattern's entity is bound to it."
  (:require [clojure.string :as str]
            [clojure.walk :as walk]))

;; ── terms ───────────────────────────────────────────────────────────────────

(defn lvar? [x] (and (symbol? x) (str/starts-with? (name x) "?")))
(defn blank? [x] (= '_ x))

(defn kind-of
  "The entity kind an attribute belongs to: its namespace."
  [a]
  (keyword (namespace a)))

(defn- resolve-term
  "[bound? value] of term `t` under binding `b`."
  [b t]
  (cond (lvar? t) (if (contains? b t) [true (get b t)] [false nil])
        (blank? t) [false nil]
        :else [true t]))

(defn values-of
  "The facts' values an attribute's stored value stands for: none for nil, each element of a
   (non-map) collection, else the value itself."
  [x]
  (cond (nil? x) []
        (map? x) [x]
        (coll? x) (remove nil? x)
        :else [x]))

(defn entity
  "The value attribute `a` is read from for entity `e`: `e` itself when it is an embedded value
   (a map), else world's entity of `a`'s kind with id `e`."
  [world a e]
  (if (map? e) e (get-in world [(kind-of a) e])))

;; ── builtins ────────────────────────────────────────────────────────────────

(defn- ordered [f] (fn [& xs] (and (every? #(or (number? %) (string? %)) xs)
                                   (apply f (map #(if (string? %) (count %) %) xs)))))

(def builtins
  "The functions a predicate or function clause may name. Ordering on non-numbers is false."
  {'= =, 'not= not=, '< (ordered <), '<= (ordered <=), '> (ordered >), '>= (ordered >=)
   'contains? (fn [c x] (boolean (and (coll? c) (contains? c x))))
   ;; the order of two values of one kind (numbers, strings, keywords): negative, zero or positive;
   ;; nil for values of different kinds. Distinct ids ordered this way count entities by a chain.
   'compare (fn [a b] (when (and (some? a) (some? b)
                                  (or (and (number? a) (number? b)) (= (type a) (type b))))
                         (compare a b)))
   'nil? nil?, 'some? some?, 'true? true?, 'false? false?
   '+ (fn [& xs] (when (every? number? xs) (apply + xs))), '- (fn [& xs] (when (every? number? xs) (apply - xs)))
   'inc (fn [x] (when (number? x) (inc x))), 'dec (fn [x] (when (number? x) (dec x)))
   'str str, 'name (fn [x] (when x (name x))), 'get get, 'count count, 'max max, 'min min
   'identity identity, 'vector vector, 'hash-map hash-map, 'empty? (fn [x] (empty? (values-of x)))
   ;; text: a predicate over a string, false for anything else
   'string? string?
   'blank? (fn [x] (and (string? x) (str/blank? x)))
   'ends-with? (fn [x s] (boolean (and (string? x) (string? s) (str/ends-with? x s))))
   'includes? (fn [x s] (boolean (and (string? x) (string? s) (str/includes? x s))))
   ;; a set of [from to] pairs, read as edges: whether they close a cycle (a self-pair is one)
   'cyclic? (fn [pairs]
              (let [ps (filter #(and (sequential? %) (= 2 (count %))) (values-of pairs))
                    succ (reduce (fn [m [a b]] (update m a (fnil conj #{}) b)) {} ps)
                    reach (fn reach [from seen]
                            (reduce (fn [seen n] (if (seen n) seen (reach n (conj seen n)))) seen (succ from)))]
                (boolean (some (fn [[a _]] (contains? (reach a #{}) a)) ps))))})

(declare run-clauses)

(defn- arg-value [b x where]
  (let [[bound? v] (resolve-term b x)]
    (when (and (lvar? x) (not bound?))
      (throw (ex-info (str "unbound variable " x " in " (pr-str where)) {:var x :clause where})))
    (if (blank? x) (throw (ex-info (str "_ in a predicate: " (pr-str where)) {:clause where})) v)))

(defn- call-builtin [{:keys [world]} b [f & args :as call]]
  (if (= 'missing? f)
    (let [[e a] args]
      (empty? (values-of (get (entity world a (arg-value b e call)) a))))
    (let [fun (or (get builtins f) (throw (ex-info (str "no builtin " f) {:fn f})))]
      (apply fun (map #(arg-value b % call) args)))))

(defn- bind-term
  "`b` with term `out` bound to (or compared with) `v`, or nil when they disagree."
  [b out v]
  (let [[bound? x] (resolve-term b out)]
    (cond (blank? out) b
          bound? (when (= x v) b)
          :else (assoc b out v))))

(defn- fn-clause
  "A function clause. Its output is a variable, or Datomic's binding forms: `[?x ...]` binds ?x
   to each element of a collection result (nil elements skipped), `[?a ?b]` destructures a tuple."
  [ctx b [call out]]
  (let [r (call-builtin ctx b call)]
    (cond
      (nil? out) (when (and r (not= false r)) [b])
      (nil? r) []
      (and (vector? out) (= '... (last out)))
      (vec (keep #(bind-term b (first out) %) (values-of (if (map? r) [r] r))))
      (vector? out)
      (if (and (sequential? r) (= (count r) (count out)))
        (if-let [b' (reduce (fn [b [t v]] (or (bind-term b t v) (reduced nil))) b (map vector out r))] [b'] [])
        [])
      :else (if-let [b' (bind-term b out r)] [b'] []))))

;; ── patterns ────────────────────────────────────────────────────────────────

(defn- pattern [{:keys [world]} b [e a v :as cl]]
  (when-not (keyword? a) (throw (ex-info (str "attribute must be a keyword: " (pr-str cl)) {:clause cl})))
  (let [[e? ev] (resolve-term b e)
        [v? vv] (resolve-term b v)
        cands (if e?
                (when-let [m (entity world a ev)] [[ev m]])
                (get world (kind-of a)))]
    (for [[id m] cands
          x (values-of (get m a))
          :when (or (not v?) (= x vv))]
      (cond-> b
        (and (lvar? e) (not e?)) (assoc e id)
        (and (lvar? v) (not v?)) (assoc v x)))))

;; ── rules ───────────────────────────────────────────────────────────────────

(defn compile-rules
  "Datomic-style rule definitions `[[(name ?a ?b) clause ..] ..]` as {name [{:params :body}]}."
  [defs]
  (reduce (fn [m [head & body]]
            (when-not (seq? head) (throw (ex-info (str "a rule head is a list: " (pr-str head)) {:head head})))
            (update m (first head) (fnil conj []) {:params (vec (rest head)) :body (vec body)}))
          {} defs))

(defn- call-rule [{:keys [rules depth] :as ctx} b [nm & args :as call]]
  (let [defs (or (get rules nm) (throw (ex-info (str "no rule " nm) {:rule nm :call call})))]
    (when (> (or depth 0) 40) (throw (ex-info (str "rule nesting too deep at " nm) {:rule nm})))
    (distinct
     (for [{:keys [params body]} defs
           :let [_ (when (not= (count params) (count args))
                     (throw (ex-info (str "rule " nm " takes " (count params) " arguments") {:call call})))
                 rb (reduce (fn [rb [p x]] (let [[bound? v] (resolve-term b x)] (if bound? (assoc rb p v) rb)))
                            {} (map vector params args))]
           r (run-clauses (update ctx :depth (fnil inc 0)) [rb] body)
           :let [b' (reduce (fn [b' [p x]]
                              (if (and (lvar? x) (not (contains? b' x)) (contains? r p)) (assoc b' x (get r p)) b'))
                            b (map vector params args))]
           :when (every? (fn [[p x]] (or (blank? x) (not (contains? r p)) (= (get r p) (second (resolve-term b' x)))))
                         (map vector params args))]
       b'))))

;; ── clauses ─────────────────────────────────────────────────────────────────

(defn- branch [c] (if (and (seq? c) (= 'and (first c))) (vec (rest c)) [c]))

(defn- clause [ctx b c]
  (cond
    (vector? c)
    (if (seq? (first c)) (or (fn-clause ctx b c) []) (pattern ctx b c))

    (seq? c)
    (case (first c)
      not (if (empty? (run-clauses ctx [b] (rest c))) [b] [])
      not-join (let [[_ vs & cs] c]
                 (if (empty? (run-clauses ctx [(select-keys b vs)] cs)) [b] []))
      or (distinct (mapcat #(run-clauses ctx [b] (branch %)) (rest c)))
      or-join (let [[_ vs & bs] c
                    inner (select-keys b vs)]
                (distinct (for [br bs, r (run-clauses ctx [inner] (branch br))
                                :let [b' (merge b (select-keys r vs))]
                                :when (every? #(or (not (contains? b %)) (= (get b %) (get r %))) vs)]
                            b')))
      and (run-clauses ctx [b] (rest c))
      (call-rule ctx b c))

    :else (throw (ex-info (str "not a clause: " (pr-str c)) {:clause c}))))

(defn run-clauses
  "Every extension of the bindings `bs` that satisfies `clauses`."
  [ctx bs clauses]
  (reduce (fn [bs c] (mapcat #(clause ctx % c) bs)) bs clauses))

(defn context [world rules] {:world world :rules (if (map? rules) rules (compile-rules rules))})

(defn q
  "Distinct bindings extending `b` (default {}) that satisfy `clauses` in `ctx`."
  ([ctx clauses] (q ctx clauses {}))
  ([ctx clauses b] (distinct (run-clauses ctx [b] clauses))))

(defn holds? [ctx clauses b] (boolean (seq (run-clauses ctx [b] clauses))))

(defn query
  "{:find [?a ..] :where [..]} as a set of tuples; `b` binds variables beforehand (Datomic's :in)."
  ([ctx qm] (query ctx qm {}))
  ([ctx {:keys [find where]} b]
   (set (for [r (q ctx where b)] (mapv #(get r %) find)))))

;; ── reading a query (for static checks and renderings) ─────────────────────

(defn clause-seq
  "Every clause nested in `clauses`, rule calls included (not expanded)."
  [clauses]
  (mapcat (fn [c]
            (cons c (when (seq? c)
                      (case (first c)
                        (not and) (clause-seq (rest c))
                        (not-join or-join) (clause-seq (mapcat branch (drop 2 c)))
                        or (clause-seq (mapcat branch (rest c)))
                        nil))))
          clauses))

(defn rule-calls [clauses]
  (for [c (clause-seq clauses) :when (and (seq? c) (not ('#{not not-join or or-join and} (first c))))] (first c)))

(defn attributes
  "Every attribute `clauses` read, through the rules they call (`rules` compiled)."
  ([clauses] (attributes clauses {}))
  ([clauses rules]
   (loop [todo [clauses] seen-rules #{} out #{}]
     (if-let [cs (first todo)]
       (let [cls (clause-seq cs)
             attrs (for [c cls :when (and (vector? c) (keyword? (second c)) (not (seq? (first c))))] (second c))
             miss (for [c cls :when (and (vector? c) (seq? (first c)) (= 'missing? (ffirst c)))] (nth (first c) 2))
             calls (remove seen-rules (rule-calls cs))]
         (recur (into (vec (rest todo)) (mapcat #(map :body (get rules %)) calls))
                (into seen-rules calls) (into out (concat attrs miss))))
       out))))

(defn vars-of [x] (set (filter lvar? (tree-seq coll? seq x))))

(defn rule-problems
  "Undefined rules called, and recursion, among compiled `rules` and the extra `clause-sets`."
  [rules clause-sets]
  (let [calls-of (fn [nm] (set (mapcat #(rule-calls (:body %)) (get rules nm))))
        undefined (for [cs clause-sets, nm (rule-calls cs) :when (not (contains? rules nm))] nm)
        undefined-in-rules (for [nm (keys rules), c (calls-of nm) :when (not (contains? rules c))] c)
        cyclic (for [nm (keys rules)
                     :when (loop [todo (vec (calls-of nm)) seen #{}]
                             (if-let [x (first todo)]
                               (cond (= x nm) true
                                     (seen x) (recur (subvec todo 1) seen)
                                     :else (recur (into (subvec todo 1) (calls-of x)) (conj seen x)))
                               false))]
                 nm)]
    (vec (concat (for [nm (distinct (concat undefined undefined-in-rules))] {:problem :undefined-rule :rule nm})
                 (for [nm cyclic] {:problem :recursive-rule :rule nm})))))

(defn subst
  "Term `t` with every bound variable replaced by its value (walks maps and vectors)."
  [b t]
  (cond (lvar? t) (if (contains? b t) (get b t) (throw (ex-info (str "unbound variable " t) {:var t})))
        (map? t) (into {} (map (fn [[k v]] [(subst b k) (subst b v)])) t)
        (vector? t) (mapv #(subst b %) t)
        (set? t) (set (map #(subst b %) t))
        :else t))

(defn rename-self
  "Clauses written over `?self` read about variable `v` instead."
  [clauses v]
  (walk/postwalk #(if (= '?self %) v %) clauses))

