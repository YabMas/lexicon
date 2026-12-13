(ns verdict.generate
  "Operations drawn as data, from the world as it stands.

   An operation's input is drawn from its value shape: a reference names an
   entity the world holds (or nil, where the reference may be nil), a
   reference marked `{:verdict/mint true}` a fresh id, and every other key is
   generated from its schema by `malli.generator`. Nothing is written per
   operation.

   The source of randomness is an ENGINE, `{:pick (fn [n]) :seed (fn [])}`:
   `pick` answers 0..n-1 and `seed` a long for Malli. `engine` builds one over
   test.check's splittable random; any other (Hegel, a recorded choice
   sequence) is a map of the same two functions."
  (:require
   [clojure.test.check.random :as random]
   [malli.core :as m]
   [malli.generator :as mg]
   [verdict.condition :as c]
   [verdict.operation :as op]))

(defn engine
  "An engine over seed `seed`."
  [seed]
  (let [r (atom (random/make-random seed))
        next! (fn [] (let [[a b] (random/split @r)] (reset! r b) (random/rand-long a)))]
    {:pick (fn [n] (if (pos? n) (mod (next!) n) 0))
     :seed next!}))

(defn chance?
  "Whether a draw of `engine` falls within `pct` percent."
  [{:keys [pick]} pct]
  (< (pick 100) pct))

(defn- base-type
  [s]
  (let [s (m/schema s)]
    (if (= :maybe (m/type s)) (recur (first (m/children s))) (m/type s))))

(defn nullable?
  "Whether schema `s` admits nil."
  [s]
  (= :maybe (m/type (m/schema s))))

(defn mint
  "A fresh id for entity `e` in `world`, of reference schema `s`: the next
   integer for an integer id, `<e>-<n>` for a string, `:<e>-<n>` for a
   keyword. Any other id needs the caller's minting (`:mint` in the options)."
  [world e s]
  (let [taken (set (keys (get world e)))
        t (base-type s)]
    (case t
      (:int int? pos-int? nat-int?) (first (remove taken (iterate inc 1)))
      (:string string?) (first (remove taken (map #(str (name e) "-" %) (range))))
      (:keyword keyword?) (first (remove taken (map #(keyword (str (name e) "-" %)) (range))))
      (throw (ex-info (str "cannot mint an id of " (pr-str (m/form s)) " for " e "; pass :mint")
                      {:entity e :schema (m/form s)})))))

(defn draw-input
  "An input for operation `o` in `world`, or nil when a reference it needs
   names nothing the world holds. `opts` may carry `:mint`, `(fn [world e s])`."
  [{:keys [pick seed]} vocab world o {:keys [mint] :or {mint mint}}]
  (reduce (fn [input {:keys [key schema attribute] :as e}]
            (cond
              (op/mint? e) (assoc input key (mint world (:to attribute) schema))
              (= :reference (:kind attribute))
              (let [ids (cond-> (c/ids world (:to attribute)) (nullable? schema) (conj nil))]
                (if (empty? ids)
                  (reduced nil)
                  (assoc input key (nth ids (pick (count ids))))))
              :else (assoc input key (mg/generate schema {:seed (seed) :size 8}))))
          {}
          (op/entries vocab o)))

(defn simplest
  "The simplest value of schema `s`, for shrinking: an enumeration's first
   value, else what Malli generates at size 0."
  [s]
  (let [s (m/schema s)]
    (if (= :enum (m/type s))
      (first (m/children s))
      (mg/generate s {:seed 0 :size 0}))))

(defn condition-holds?
  "Whether condition `cnd` of operation `o` holds of `input` in `world`,
   `before` being the world before (for an effect)."
  [vocab o input world before cnd]
  (c/holds? {:vocab vocab :world world :before before :params input}
            (:operation/input o) input (if (nil? cnd) true cnd)))

(def defaults
  "Guided: a step looks for an operation its `requires` admits, except one in
   `refuse-pct` percent, which looks for one it refuses, so refusals stay
   tested; each look redraws up to `tries` times. `assumes` is always
   honoured. `weights`, `{operation-name positive-int}`, makes an operation
   that many times as likely to be looked at as one left out (weight 1)."
  {:guided? true :refuse-pct 10 :tries 30 :weights {}})

(defn- weighted-pick
  "One of `ops`, each as likely as its weight in `weights` (1 when absent)."
  [{:keys [pick]} ops weights]
  (if (empty? weights)
    (nth ops (pick (count ops)))
    (let [ws (mapv #(get weights (:operation/name %) 1) ops)
          r (pick (reduce + ws))]
      (loop [i 0 acc 0]
        (let [acc (+ acc (nth ws i))]
          (if (or (< r acc) (= i (dec (count ops)))) (nth ops i) (recur (inc i) acc)))))))

(defn draw-step
  "A step `{:op name :input value}` for `world`, from operations `ops`; nil
   when none could be drawn."
  [engine vocab world ops opts]
  (let [{:keys [guided? refuse-pct tries weights]} (merge defaults opts)
        want-refusal? (chance? engine refuse-pct)
        ops (vec ops)]
    (loop [n 0 fallback nil]
      (if (> n tries)
        fallback
        (let [o (weighted-pick engine ops weights)
              input (draw-input engine vocab world o opts)]
          (if (or (nil? input)
                  (not (condition-holds? vocab o input world nil (:operation/assumes o))))
            (recur (inc n) fallback)
            (let [st {:op (:operation/name o) :input input}]
              (if (or (not guided?)
                      (= want-refusal?
                         (not (condition-holds? vocab o input world nil (:operation/requires o)))))
                st
                (recur (inc n) (or fallback st))))))))))
