(ns clojure-tasks.task-c6)

(defn make-network [routes]
  (into {}
        (for [[origin destinations] routes]
          [origin
           (into {}
                 (for [[destination {:keys [price tickets]}] destinations]
                   (do
                     (when-not (and (nat-int? price) (nat-int? tickets))
                       (throw (ex-info "Price and tickets must be non-negative integers"
                                       {:origin origin :destination destination})))
                     [destination {:price price :seats (ref tickets)}])))])))

(defn- cheapest-route [network origin destination]
  (loop [frontier (sorted-map [0 0] [origin])
         settled #{}
         order 0]
    (when-let [[[price :as priority] path] (first frontier)]
      (let [airport (peek path)
            remaining (dissoc frontier priority)]
        (cond
          (contains? settled airport) (recur remaining settled order)
          (= airport destination) {:route path :price price}
          :else
          (let [settled (conj settled airport)
                [pending last-order]
                (reduce-kv (fn [[pending order] next-airport {fare :price :keys [seats]}]
                             (if (and (not (contains? settled next-airport)) (pos? @seats))
                               (let [next-order (inc order)]
                                 [(assoc pending [(+' price fare) next-order]
                                         (conj path next-airport))
                                  next-order])
                               [pending order]))
                           [remaining order]
                           (get network airport {}))]
            (recur pending settled last-order)))))))

(defn book! [network origin destination timeout-ms]
  (when-not (nat-int? timeout-ms)
    (throw (IllegalArgumentException. "Timeout must be a non-negative integer")))
  (let [attempts (volatile! 0)
        started (System/nanoTime)
        timeout-ns (*' timeout-ms 1000000)
        expired? #(>= (- (System/nanoTime) started) timeout-ns)
        booking (dosync
                  (vswap! attempts inc)
                  (if (expired?)
                    {:status :timeout}
                    (let [{:keys [route] :as choice} (cheapest-route network origin destination)]
                      (cond
                        (expired?) {:status :timeout}
                        (nil? choice) {:status :unavailable}
                        :else (do
                                (doseq [[from to] (partition 2 1 route)]
                                  (alter (get-in network [from to :seats]) dec))
                                (assoc choice :status :booked))))))]
    (assoc booking :transaction-attempts @attempts :stm-restarts (dec @attempts))))

(defn simulate [routes customers timeout-ms]
  (let [network (make-network routes)
        start (promise)
        started (System/nanoTime)
        workers (mapv (fn [[origin destination]]
                        (future
                          @start
                          (assoc (book! network origin destination timeout-ms)
                                 :origin origin :destination destination)))
                      customers)]
    (deliver start true)
    (let [bookings (mapv deref workers)]
      {:timeout-ms timeout-ms
       :elapsed-ms (/ (- (System/nanoTime) started) 1e6)
       :statuses (frequencies (map :status bookings))
       :transaction-attempts (transduce (map :transaction-attempts) + bookings)
       :stm-restarts (transduce (map :stm-restarts) + bookings)
       :bookings bookings
       :remaining (into {}
                        (for [[origin destinations] network]
                          [origin (into {} (for [[destination {:keys [seats]}] destinations]
                                             [destination @seats]))]))})))

(defn -main [& args]
  (let [routes {:novosibirsk {:moscow {:price 8 :tickets 12}
                              :kazan {:price 3 :tickets 8}
                              :petersburg {:price 17 :tickets 4}}
                :kazan {:moscow {:price 3 :tickets 8}}
                :moscow {:petersburg {:price 5 :tickets 20}}}
        customers (repeat 24 [:novosibirsk :petersburg])
        timeouts (if (seq args) (map parse-long args) [0 1 1000])]
    (try
      (doseq [timeout timeouts]
        (let [result (simulate routes customers timeout)]
          (prn (dissoc result :bookings :remaining))))
      (finally (shutdown-agents)))))
