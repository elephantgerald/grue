(ns zork1.actions
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]))

;;; ---------------------------------------------------------------------------
;;; World state — mirrors ZIL globals
;;; ---------------------------------------------------------------------------

(def world       (atom nil))            ; loaded from 1dungeon.edn
(def here        (atom :west-of-house)) ; current room  — ZIL: HERE
(def winner      (atom :adventurer))    ; current actor — ZIL: WINNER
(def turns       (atom 0))              ; move counter  — ZIL: MOVES
(def score       (atom 0))              ; current score — ZIL: SCORE
(def base-score  (atom 0))              ; pickup total  — ZIL: BASE-SCORE
(def won-flag    (atom false))          ; endgame flag  — ZIL: WON-FLAG
(def rug-moved   (atom false))          ; rug moved in living room — ZIL: RUG-MOVED
(def lit         (atom false))          ; current room is lit — ZIL: <GLOBAL LIT <>>
(def lamp-power  (atom nil))            ; lamp fuel remaining (nil = off); set to 185 on lamp-on

;;; ---------------------------------------------------------------------------
;;; World loading
;;; ---------------------------------------------------------------------------

(declare update-lit! score-upd v-look dispatch-action)

(defn load-world! []
  (reset! world (edn/read-string (slurp (io/resource "1dungeon.edn"))))
  (reset! here :west-of-house)
  (reset! winner :adventurer)
  (reset! turns 0)
  (reset! score 0)
  (reset! base-score 0)
  (reset! won-flag false)
  (reset! rug-moved false)
  (reset! lamp-power nil)
  (update-lit!))

;;; ---------------------------------------------------------------------------
;;; World queries
;;; ---------------------------------------------------------------------------

(defn get-room [room-key]
  (get-in @world [:rooms room-key]))

(defn get-object [obj-key]
  (let [obj (get-in @world [:objects obj-key])]
    (when (nil? obj)
      (throw (ex-info (str "Object not found in world: " obj-key) {:obj-key obj-key})))
    obj))

;;; In ZIL FIRST?/NEXT? order: ascending :order (see the note in 1dungeon.edn).
(defn objects-in [location-key]
  (sort-by (fn [[_ obj]] (:order obj 0))
           (filter (fn [[_ obj]] (= (:location obj) location-key))
                   (:objects @world))))

(defn objects-carried []
  (objects-in @winner))

;;; move! mirrors ZIL MOVE: like Z-machine insert_obj, the object becomes the
;;; destination's first child, so it gets an :order below every sibling's.
(defn move! [obj-key dest]
  (let [first-order (reduce min 1 (map (fn [[_ o]] (:order o 0)) (objects-in dest)))]
    (swap! world update-in [:objects obj-key] assoc :location dest :order (dec first-order))))

;;; flag? mirrors ZIL FSET?
(defn flag? [obj flag]
  (contains? (:flags obj) flag))

;;; ---------------------------------------------------------------------------
;;; Light system — ZIL: LIT? (gparser.zil:1333), GLOBAL LIT (gverbs.zil:1626)
;;; ---------------------------------------------------------------------------

;;; ZIL LIT? checks: room :onbit OR winner carries object with :lightbit + :onbit.
(defn lit? []
  (or (flag? (get-room @here) :onbit)
      (some (fn [[_ obj]] (and (flag? obj :lightbit) (flag? obj :onbit)))
            (objects-carried))))

(defn update-lit! []
  (reset! lit (lit?)))

;;; ---------------------------------------------------------------------------
;;; JIGS-UP — ZIL: JIGS-UP macro. Prints death message and ends the game.
;;; ---------------------------------------------------------------------------

;;; ZIL JIGS-UP (1actions.zil:4046): prints desc, deducts 10 score, shows death block.
;;; Omits: LUCKY/"Bad luck, huh?", DEATHS counter, resurrection — deferred to later issue.
(defn jigs-up [msg]
  (println msg)
  (score-upd -10)
  (println "\n    ****  You have died  ****\n")
  :quit)

;;; ---------------------------------------------------------------------------
;;; Lamp fuel — ZIL: I-LANTERN interrupt (1actions.zil:2315)
;;; LAMP-TABLE: [100, msg, 70, msg, 15, msg, 0] — total 185 turns of light.
;;; lamp-power counts down each turn the lamp is on; reset to 185 by v-lamp-on.
;;; ---------------------------------------------------------------------------

(defn tick-lamp! []
  (let [lamp (get-object :lamp)]
    (when (and (flag? lamp :onbit) (not (flag? lamp :rmungbit)))
      ;; lamp-power is set to 185 by v-lamp-on before :onbit is set.
      ;; fnil dec 185 provides a safe fallback but should never trigger in normal play.
      (swap! lamp-power (fnil dec 185))
      (let [power    @lamp-power
            visible? (#{@winner @here} (:location lamp))]
        (cond
          (< power 0)
          (do (swap! world update-in [:objects :lamp :flags] disj :onbit)
              (swap! world update-in [:objects :lamp :flags] conj :rmungbit)
              (update-lit!)
              (when visible?
                (println "You'd better have more light than from the brass lantern.")))
          (= power 85) (when visible? (println "The lamp appears a bit dimmer."))
          (= power 15) (when visible? (println "The lamp is definitely dimmer now."))
          (= power 0)  (when visible? (println "The lamp is nearly out.")))))))

;;; ---------------------------------------------------------------------------
;;; CLOCKER — ZIL: ROUTINE CLOCKER (gclock.zil:43). One game turn: run the
;;; interrupts (only the lamp is modeled so far) and increment MOVES.
;;; ---------------------------------------------------------------------------

(defn clocker! []
  (swap! turns inc)
  (tick-lamp!))

;;; ---------------------------------------------------------------------------
;;; V-LAMP-ON / V-LAMP-OFF — ZIL: gverbs.zil:786 / gverbs.zil:771
;;; The LANTERN object handler runs first via dispatch-action (#48): its
;;; burned-out (RMUNGBIT) branches return truthy to pre-empt these verbs.
;;; ---------------------------------------------------------------------------

(defn v-lamp-on [obj-key]
  (let [obj (get-object obj-key)]
    (cond
      ;; ZIL: object ACTION (LANTERN) runs before V-LAMP-ON; truthy = pre-empt.
      (dispatch-action obj-key :lamp-on)
      nil

      (not (flag? obj :lightbit))
      (if (flag? obj :burnbit)
        (println (str "If you wish to burn the " (:desc obj) ", you should say so."))
        (println "You can't turn that on."))

      (flag? obj :onbit)
      (println "It is already on.")

      :else
      (do (reset! lamp-power 185)
          (swap! world update-in [:objects obj-key :flags] conj :onbit)
          (println (str "The " (:desc obj) " is now on."))
          (when (not @lit)
            (update-lit!)
            (println)
            (v-look))
          :turn))))

(defn v-lamp-off [obj-key]
  (let [obj (get-object obj-key)]
    (cond
      ;; ZIL: object ACTION (LANTERN) runs before V-LAMP-OFF; truthy = pre-empt.
      (dispatch-action obj-key :lamp-off)
      nil

      (not (flag? obj :lightbit))
      (println "You can't turn that off.")

      (not (flag? obj :onbit))
      (println "It is already off.")

      :else
      (do (swap! world update-in [:objects obj-key :flags] disj :onbit)
          (when @lit (update-lit!))
          (println (str "The " (:desc obj) " is now off."))
          (when (not @lit)
            (println "It is now pitch black."))
          :turn))))

;;; ---------------------------------------------------------------------------
;;; SCORE-UPD / SCORE-OBJ — ZIL: ROUTINE SCORE-UPD / ROUTINE SCORE-OBJ
;;; ---------------------------------------------------------------------------

;;; ZIL: SCORE-UPD — add n to both base-score and score.
;;; At 350 points (first time): set WON-FLAG, clear MAP :invisible, clear
;;; WEST-OF-HOUSE :touchbit, and print the endgame whisper (gverbs.zil:1855–1866).
;;;
;;; Two won-flag paths:
;;;   won-flag atom       — guards against re-triggering this endgame block
;;;   [:flags :won-flag]  — load-bearing for v-walk :if gates (e.g. :stone-barrow exit)
;;; Both are set here and both are reset (atom explicitly; world implicitly via EDN reload).
(defn score-upd [n]
  (swap! base-score + n)
  (swap! score + n)
  (when (and (= @score 350) (not @won-flag))
    (reset! won-flag true)
    (swap! world assoc-in [:flags :won-flag] true)
    (swap! world update-in [:objects :map :flags] (fnil disj #{}) :invisible)
    (swap! world update-in [:rooms :west-of-house :flags] disj :touchbit)
    (println "An almost inaudible voice whispers in your ear, \"Look to your treasures for the final secret.\"")))

;;; ZIL: SCORE-OBJ — award entity's :value points (once only: zeroed after).
;;; Works for both objects (:objects) and rooms (:rooms), matching ZIL where
;;; rooms and objects share the same property table (V-WALK calls SCORE-OBJ on
;;; the destination room, gverbs.zil:2122).
(defn score-obj [entity-key]
  (let [path (if (get-in @world [:objects entity-key])
               [:objects entity-key :value]
               [:rooms entity-key :value])
        v    (get-in @world path 0)]
    (when (pos? v)
      (score-upd v)
      (swap! world assoc-in path 0))))

;;; ---------------------------------------------------------------------------
;;; Room action handlers — ZIL: ROUTINE WEST-HOUSE (RARG)
;;; Dispatch on room key, called with a message keyword (:m-look etc.)
;;; ---------------------------------------------------------------------------

(defmulti room-action (fn [room-key _msg] room-key))

(defmethod room-action :west-house [_ msg]
  (when (= msg :m-look)
    (println "You are standing in an open field west of a white house, with a boarded front door.")))

;;; EAST-HOUSE — description depends on whether kitchen window is open
(defmethod room-action :east-house [_ msg]
  (when (= msg :m-look)
    (let [window (get-object :kitchen-window)]
      (print "You are behind the white house. A path leads into the forest to the east. In one corner of the house there is a small window which is ")
      (if (flag? window :openbit)
        (println "open.")
        (println "slightly ajar.")))))

;;; FOREST-ROOM — M-LOOK handled by :ldesc on the room; handler is for climbing only
(defmethod room-action :forest-room [_ _] nil)

;;; TREE-ROOM — ZIL: ROUTINE TREE-ROOM (RARG)
(defmethod room-action :tree-room [_ msg]
  (when (= msg :m-look)
    (println "You are about 10 feet above the ground nestled among some large branches. The nearest branch above you is above your reach.")))

;;; CLEARING-FCN — ZIL: ROUTINE CLEARING-FCN (RARG)
;;; M-LOOK: base clearing description. Grate state handled when grate is implemented.
(defmethod room-action :clearing-fcn [_ msg]
  (when (= msg :m-look)
    (println "You are in a clearing, with a forest surrounding you on all sides. A path leads south.")))

;;; STONE-BARROW-FCN — M-LOOK handled by :ldesc; handler is for entering only
(defmethod room-action :stone-barrow-fcn [_ _] nil)

;;; KITCHEN-FCN — ZIL: ROUTINE KITCHEN-FCN (RARG) in 1actions.zil:385 (ZIL source is read-only)
;;; M-LOOK description interpolates kitchen-window state.
(defmethod room-action :kitchen-fcn [_ msg]
  (when (= msg :m-look)
    (let [window (get-object :kitchen-window)]
      (print "You are in the kitchen of the white house. A table seems to have been used recently for the preparation of food. A passage leads to the west and a dark staircase can be seen leading upward. A dark chimney leads down and to the east is a small window which is ")
      (if (flag? window :openbit)
        (println "open.")
        (println "slightly ajar.")))))

;;; LIVING-ROOM-FCN — ZIL: ROUTINE LIVING-ROOM-FCN (RARG) in 1actions.zil:449 (ZIL source is read-only)
;;; M-LOOK description varies based on rug-moved flag and trap-door openbit.
;;; Note: ZIL M-LOOK also branches on MAGIC-FLAG (cyclops door text, 1actions.zil:453-458) — not yet implemented.
(defmethod room-action :living-room-fcn [_ msg]
  (when (= msg :m-look)
    (let [rug-moved  @rug-moved
          door-open  (flag? (get-object :trap-door) :openbit)]
      (print "You are in the living room. There is a doorway to the east, a wooden door with strange gothic lettering to the west, which appears to be nailed shut, a trophy case, ")
      (println (cond
                 (and rug-moved door-open) "and a rug lying beside an open trap door."
                 rug-moved                 "and a closed trap door at your feet."
                 door-open                 "and an open trap door at your feet."
                 :else                     "and a large oriental rug in the center of the room.")))))

;;; CELLAR-FCN — ZIL: ROUTINE CELLAR-FCN (RARG) in 1actions.zil:531 (ZIL source is read-only)
;;; M-LOOK: fixed description.
;;; M-ENTER: if trap-door was open and untouched, crash it shut (1actions.zil:537-543).
(defmethod room-action :cellar-fcn [_ msg]
  (case msg
    :m-look
    (println "You are in a dark and damp cellar with a narrow passageway leading north, and a crawlway to the south. On the west is the bottom of a steep metal ramp which is unclimbable.")

    :m-enter
    (let [trap (get-object :trap-door)]
      (when (and (flag? trap :openbit) (not (flag? trap :touchbit)))
        ;; ZIL: FCLEAR TRAP-DOOR OPENBIT, FSET TRAP-DOOR TOUCHBIT (1actions.zil:540-541).
        ;; Does NOT touch :invisible — that is cleared by the rug puzzle handler (RUG-FCN MOVE).
        (swap! world update-in [:objects :trap-door :flags] #(-> % (disj :openbit) (conj :touchbit)))
        (println "The trap door crashes shut, and you hear someone barring it.")
        (println)))

    nil))

;;; Default — room has no special handler
(defmethod room-action :default [_ _] nil)

;;; ---------------------------------------------------------------------------
;;; Object action handlers — ZIL: object ACTION property (e.g. ROUTINE LANTERN)
;;;
;;; In ZIL, PERFORM calls an object's ACTION routine before the verb's default
;;; handler; RTRUE pre-empts the default, RFALSE lets it run. We dispatch on the
;;; object's :action property value (same pattern as room-action) — e.g.
;;; :lantern, :mailbox-f in 1dungeon.edn. A truthy return means the handler took over
;;; (ZIL RTRUE); nil means fall through to the verb handler (ZIL RFALSE).
;;; ---------------------------------------------------------------------------

;;; Handlers receive the parse state PERFORM exposes as ZIL globals, as a map:
;;; {:prsa verb :prso direct-object :prsi indirect-object}. In ZIL, PERFORM
;;; applies PRSI's ACTION before PRSO's (gmain.zil:214, 222), so an object's
;;; handler can run when it is *not* the direct object — handlers that care
;;; must check :prso/:prsi themselves, as ZIL routines check ,PRSO / ,PRSI.
(defmulti object-action (fn [action _parse] action))

;;; ZIL: <TELL ... CR> <RTRUE> — the pre-empt idiom. A handler that prints its
;;; own response must also return truthy, or the verb handler runs too (double
;;; output, and e.g. a wrongful take). `handled` makes the two inseparable:
;;; write blocking branches as (handled "msg"), never a bare println.
(defn handled [& msg]
  (apply println msg)
  :m-handled)

;;; ZIL: ROUTINE LANTERN (1actions.zil:2230). Only the RMUNGBIT (burned-out)
;;; cases return RTRUE to pre-empt V-LAMP-ON/V-LAMP-OFF; everything else falls
;;; through so the verb handler runs. LANTERN is lamp-specific in ZIL, so this
;;; references ,LAMP directly. THROW/EXAMINE branches are deferred until those
;;; verbs are implemented.
;;; The healthy branches are not pure pass-throughs in ZIL: they ENABLE/DISABLE
;;; the I-LANTERN fuel interrupt before returning RFALSE. Here that is modeled
;;; by tick-lamp!, which only counts down while the lamp has :onbit — set and
;;; cleared by V-LAMP-ON/V-LAMP-OFF — so this handler returns nil for them.
(defmethod object-action :lantern [_ {:keys [prsa]}]
  (case prsa
    :lamp-on  (when (flag? (get-object :lamp) :rmungbit)
                (handled "A burned-out lamp won't light."))
    :lamp-off (when (flag? (get-object :lamp) :rmungbit)
                (handled "The lamp has already burned out."))
    nil))

;;; ZIL: ROUTINE MAILBOX-F (1actions.zil:2259). The PRSO check matters once
;;; PRSI dispatch exists: TAKE LEAFLET FROM MAILBOX applies MAILBOX-F with the
;;; mailbox as PRSI, and must not claim the mailbox is anchored.
(defmethod object-action :mailbox-f [_ {:keys [prsa prso]}]
  (when (and (= prsa :take) (= prso :mailbox))
    (handled "It is securely anchored.")))

;;; Default — an :action value with no handler defined: fall through to the verb.
;;; Most :action values in 1dungeon.edn have no handler yet, so this is the
;;; common path. It is also where a misspelled defmethod key silently lands;
;;; actions-test/every-object-action-handler-matches-an-edn-action guards that.
(defmethod object-action :default [_ _] nil)

;;; ZIL: PERFORM's call to PRSO's ACTION routine. Looks up :action on the object
;;; and invokes the matching object-action handler with obj-key as PRSO.
;;; Returns the handler's value (truthy = skip the verb handler), or nil if the
;;; object has no :action. PRSI dispatch is not modeled yet (no verb takes an
;;; indirect object through dispatch-action), so :prsi is always nil for now.
;;; Precondition: obj-key must be a resolved world object — get-object throws
;;; otherwise. Verb handlers are safe because perform short-circuits :not-found
;;; before dispatch; ZIL's APPLY on a missing ACTION no-ops instead, so wiring
;;; this in ahead of parse resolution would need a guard.
(defn dispatch-action [obj-key verb]
  (when-let [action (:action (get-object obj-key))]
    (object-action action {:prsa verb :prso obj-key :prsi nil})))

;;; ---------------------------------------------------------------------------
;;; V-LOOK-INSIDE — ZIL: ROUTINE V-LOOK-INSIDE
;;; ---------------------------------------------------------------------------

(defn v-look-inside [obj-key]
  (let [obj      (get-object obj-key)
        contents (objects-in obj-key)]
    (if-not (flag? obj :openbit)
      (println (str "The " (:desc obj) " is closed."))
      (if (empty? contents)
        (println (str "The " (:desc obj) " is empty."))
        (do
          (println (str "The " (:desc obj) " contains:"))
          (doseq [[_ o] contents]
            (println (str "  A " (:desc o)))))))))

;;; ---------------------------------------------------------------------------
;;; V-EXAMINE — ZIL: ROUTINE V-EXAMINE
;;; ---------------------------------------------------------------------------

(defn v-examine [obj-key]
  (let [obj (get-object obj-key)]
    (cond
      (:text obj)          (println (:text obj))
      (flag? obj :contbit) (v-look-inside obj-key)
      :else                (println (str "There's nothing special about the "
                                         (:desc obj) ".")))))

;;; ---------------------------------------------------------------------------
;;; V-OPEN — ZIL: ROUTINE V-OPEN
;;; ---------------------------------------------------------------------------

(defn v-open [obj-key]
  (let [obj (get-object obj-key)]
    (cond
      (not (or (flag? obj :contbit)
               (flag? obj :doorbit)))
      (println (str "You must tell me how to do that to a " (:desc obj) "."))

      (flag? obj :openbit)
      (println "It is already open.")

      :else
      (do
        (swap! world update-in [:objects obj-key :flags] conj :openbit :touchbit)
        (let [contents (seq (objects-in obj-key))]
          (cond
            ;; one untouched item with an fdesc — show fdesc
            (and (= 1 (count contents))
                 (not (flag? (val (first contents)) :touchbit))
                 (:fdesc (val (first contents))))
            (do (println (str "The " (:desc obj) " opens."))
                (println (:fdesc (val (first contents)))))

            ;; empty or transparent
            (nil? contents)
            (println "Opened.")

            ;; anything else — list contents
            :else
            (do (print (str "Opening the " (:desc obj) " reveals "))
                (println (str (str/join ", "
                               (map (fn [[_ o]] (str "a " (:desc o))) contents))
                              "."))))
          :turn)))))

;;; ---------------------------------------------------------------------------
;;; V-READ — ZIL: ROUTINE V-READ
;;; ---------------------------------------------------------------------------

(defn v-read [obj-key]
  (let [obj (get-object obj-key)]
    (if (flag? obj :readbit)
      (do (println (:text obj)) :turn)
      (println (str "How does one read a " (:desc obj) "?")))))

;;; ---------------------------------------------------------------------------
;;; V-LOOK — ZIL: ROUTINE V-LOOK + DESCRIBE-OBJECTS
;;; Always shows full description. Sets :touchbit to mark room as visited.
;;; Rooms with :ldesc print it directly. Rooms with :action call the handler.
;;; ---------------------------------------------------------------------------

;;; Room object listing, ported from ZIL DESCRIBE-OBJECTS, PRINT-CONT,
;;; DESCRIBE-OBJECT, FIRSTER and SEE-INSIDE? (gverbs.zil:1681-1840).
;;; Not ported, since nothing uses them yet: vehicles (PRINT-CONT's AV), DESCFCN
;;; (only BAT has one), and inventory listing (INV?, FIRSTER's "You are carrying:",
;;; " (being worn)"). v-inventory does its own listing.

(def ^:private indents ["" "  " "    " "      " "        " "          "]) ; ZIL INDENTS

(defn see-inside? [obj]
  (and (not (flag? obj :invisible))
       (or (flag? obj :transbit) (flag? obj :openbit))))

(defn- untouched-fdesc [obj]
  (when-not (flag? obj :touchbit) (:fdesc obj)))

;;; Prints a container's header line. Truthy when it printed one; a room gets none.
(defn- firster [obj-key level]
  (let [obj (get-in @world [:objects obj-key])]
    (cond
      (= obj-key :trophy-case)
      (do (println "Your collection of treasures consists of:") true)

      obj
      (do (print (get indents (max level 0)))
          (println (cond (flag? obj :surfacebit) (str "Sitting on the " (:desc obj) " is: ")
                         (flag? obj :actorbit)   (str "The " (:desc obj) " is holding: ")
                         :else                   (str "The " (:desc obj) " contains:")))
          true))))

(declare print-cont)

;;; Level 0 is the room itself: FDESC/LDESC or "There is a X here.". Deeper
;;; levels are indented list entries under a FIRSTER header.
(defn- describe-object [obj-key level]
  (let [obj (get-object obj-key)
        lit (when (flag? obj :onbit) " (providing light)")]
    (println
     (cond
       (and (zero? level) (or (untouched-fdesc obj) (:ldesc obj)))
       (or (untouched-fdesc obj) (:ldesc obj))

       (zero? level) (str "There is a " (:desc obj) " here" lit ".")
       :else         (str (get indents level) "A " (:desc obj) lit)))
    (when (and (see-inside? obj) (seq (objects-in obj-key)))
      (print-cont obj-key level))))

;;; PRINT-CONT's first pass: untouched FDESCs, and what can be seen inside
;;; those objects. Returns the flags the second pass starts from: ZIL 1ST? and
;;; SHIT, named :first? and :quiet? here.
(defn- print-fdescs [contents]
  (reduce (fn [st [k o]]
            (if-not (and (not (flag? o :invisible)) (untouched-fdesc o))
              st
              (let [printed? (when-not (flag? o :ndescbit)
                               (println (:fdesc o))
                               true)
                    nested?  (and (see-inside? o)
                                  (seq (objects-in k))
                                  (print-cont k 0))]
                (cond-> st
                  printed? (assoc :quiet? false)
                  nested?  (assoc :first? false)))))
          {:first? true :quiet? true}
          contents))

;;; PRINT-CONT: lists the visible contents of obj-key. Truthy if it printed
;;; anything. After the FDESC pass, it describes the remaining objects, with the
;;; FIRSTER header before the first of them. A quirk of the original: if the
;;; FDESC pass printed a container's contents, the header is skipped.
(defn print-cont [obj-key level]
  (let [contents (objects-in obj-key)]
    (if (empty? contents)
      true ; ZIL: <COND (<NOT <SET Y <FIRST? .OBJ>>> <RTRUE>)>
      (loop [[[k o] & more] contents
             {:keys [first? quiet? level] :as st} (assoc (print-fdescs contents) :level level)]
        (cond
          (nil? k)
          (not (and first? quiet?))

          (or (flag? o :invisible) (untouched-fdesc o))
          (recur more st)

          (not (flag? o :ndescbit))
          (let [level (if first?
                        (inc (if (firster obj-key level) (max level 0) level))
                        level)
                level (max level 0)]
            (describe-object k level)
            (recur more (assoc st :first? false :level level)))

          (and (seq (objects-in k)) (see-inside? o))
          (do (print-cont k (inc level))
              (recur more st))

          :else
          (recur more st))))))

(defn describe-objects []
  (when (seq (objects-in @here))
    (print-cont @here -1)))

;;; ZIL DESCRIBE-ROOM (gverbs.zil:1637): returns false (no-op) when dark.
;;; Touchbit is NOT set in darkness — only set when player can actually see the room.
(defn v-look []
  (if (not @lit)
    (println "It is pitch black. You are likely to be eaten by a grue.")
    (do
      (swap! world update-in [:rooms @here :flags] conj :touchbit)
      (let [room (get-room @here)]
        (println (:desc room))
        (if (:ldesc room)
          (println (:ldesc room))
          (room-action (:action room) :m-look))
        (describe-objects)))))

;;; ---------------------------------------------------------------------------
;;; V-LOOK-BRIEF — room name + objects only, no long description
;;; ZIL: DESCRIBE-ROOM when TOUCHBIT already set (room previously visited)
;;; ---------------------------------------------------------------------------

(defn v-look-brief []
  (if (not @lit)
    (println "It is pitch black. You are likely to be eaten by a grue.")
    (do (println (:desc (get-room @here)))
        (describe-objects))))

;;; ---------------------------------------------------------------------------
;;; ARRIVE! — called on entering a room via movement
;;; Precondition: @here has already been updated to the destination room.
;;; Fires M-ENTER on the room action handler (side effects: trap-door close, etc.)
;;; then shows full or brief description depending on :touchbit.
;;; ---------------------------------------------------------------------------

(defn arrive! []
  (if (nil? (get-room @here))
    (println "That part of the world isn't implemented yet.")
    (do
      (room-action (:action (get-room @here)) :m-enter)
      (update-lit!)
      (if (flag? (get-room @here) :touchbit)
        (v-look-brief)
        (v-look)))))

;;; ---------------------------------------------------------------------------
;;; V-CLOSE — ZIL: ROUTINE V-CLOSE
;;; ---------------------------------------------------------------------------

(defn v-close [obj-key]
  (let [obj (get-object obj-key)]
    (cond
      (not (or (flag? obj :contbit)
               (flag? obj :doorbit)))
      (println (str "You must tell me how to do that to a " (:desc obj) "."))

      (not (flag? obj :openbit))
      (println "It is already closed.")

      :else
      (do
        (swap! world update-in [:objects obj-key :flags] disj :openbit)
        (println "Closed.")
        :turn))))

;;; ---------------------------------------------------------------------------
;;; V-PUT — ZIL: ROUTINE V-PUT
;;; Move prso into prsi (a container), checking open and capacity.
;;; ---------------------------------------------------------------------------

(defn v-put [obj-key container-key]
  (let [obj       (get-object obj-key)
        container (get-object container-key)]
    (cond
      (nil? container)
      (println "I don't know what you mean.")

      (not= (:location obj) @winner)
      (println "You're not holding that.")

      (not (flag? container :contbit))
      (println (str "You can't put anything in the " (:desc container) "."))

      (not (flag? container :openbit))
      (println (str "The " (:desc container) " is closed."))

      :else
      (do
        (move! obj-key container-key)
        (swap! world update-in [:objects obj-key :flags] (fnil conj #{}) :touchbit)
        (score-obj obj-key)
        (println "Done.")
        :turn))))

;;; ---------------------------------------------------------------------------
;;; V-TAKE — ZIL: ROUTINE V-TAKE + ITAKE
;;; TRYTAKEBIT: run the object's ACTION first — truthy return, stop.
;;; TAKEBIT:    move to player inventory (@winner, as ZIL MOVE ... WINNER).
;;; Known deviation: ZIL PERFORM applies PRSO's ACTION for every object before
;;; V-TAKE runs, and V-TAKE/ITAKE never test TRYTAKEBIT (it is a parser and
;;; V-PUT flag). Gating dispatch on :trytakebit here is a local shortcut.
;;; ---------------------------------------------------------------------------

(defn v-take [obj-key]
  (let [obj (get-object obj-key)]
    (cond
      ;; already carrying it
      (= (:location obj) @winner)
      (println "You already have that.")

      ;; TRYTAKEBIT — give the object's ACTION a chance to block it
      ;; (ZIL: PERFORM's ACTION call, which precedes V-TAKE)
      (and (flag? obj :trytakebit)
           (dispatch-action obj-key :take))
      nil

      ;; TAKEBIT — take it; award any pickup score (ZIL: SCORE-OBJ in ITAKE)
      (flag? obj :takebit)
      ;; ITAKE: MOVE, FCLEAR NDESCBIT, FSET TOUCHBIT (gverbs.zil:1948-1950)
      (do (move! obj-key @winner)
          (swap! world update-in [:objects obj-key :flags]
                 #(-> (or % #{}) (disj :ndescbit) (conj :touchbit)))
          (score-obj obj-key)
          (println "Taken.")
          :turn)

      :else
      (println "You can't take that."))))

;;; ---------------------------------------------------------------------------
;;; V-INVENTORY — ZIL: ROUTINE V-INVENTORY
;;; ---------------------------------------------------------------------------

(defn v-inventory []
  (let [carrying (seq (objects-carried))]
    (if-not carrying
      (println "You are empty-handed.")
      (do
        (println "You are carrying:")
        (doseq [[_ obj] carrying]
          (println (str "  A " (:desc obj))))))))

;;; ---------------------------------------------------------------------------
;;; V-DROP — ZIL: ROUTINE V-DROP
;;; ---------------------------------------------------------------------------

(defn v-drop [obj-key]
  (let [obj (get-object obj-key)]
    (if (not= (:location obj) @winner)
      ;; ZIL: DROP's syntax has HAVE, so the parser rejects this before V-DROP
      ;; runs — a parser failure, which costs no turn.
      (do (println "You're not holding that.")
          :parse-fail)
      (do
        (move! obj-key @here)
        (println "Dropped.")
        :turn))))

;;; ---------------------------------------------------------------------------
;;; V-WAIT — ZIL: ROUTINE V-WAIT
;;; ---------------------------------------------------------------------------

(defn v-wait []
  ;; ZIL V-WAIT (gverbs.zil:1514) runs CLOCKER 3 times, then sets CLOCK-WAIT
  ;; so the main loop's own CLOCKER call is skipped.
  (println "Time passes.")
  (dotimes [_ 3] (clocker!))
  :clock-wait)

;;; ---------------------------------------------------------------------------
;;; V-DIAGNOSE — ZIL: ROUTINE V-DIAGNOSE
;;; ---------------------------------------------------------------------------

(defn v-diagnose []
  (println "You are in perfect health."))

;;; ---------------------------------------------------------------------------
;;; V-MOVE — ZIL: ROUTINE V-MOVE (push/pull/move)
;;; ---------------------------------------------------------------------------

(defn v-move [obj-key]
  (let [obj (get-object obj-key)]
    (cond
      (nil? obj)
      (println "I don't see that here.")

      (not (#{@here @winner} (:location obj)))
      (println "I don't see that here.")

      :else
      (println "You can't move that."))))

;;; ---------------------------------------------------------------------------
;;; V-SCORE — ZIL: ROUTINE V-SCORE in 1actions.zil
;;; ---------------------------------------------------------------------------

(defn v-score []
  (println (str "Your score is " @score " (total of 350 points), in " @turns
                (if (= @turns 1) " move." " moves.")))
  (println (str "This gives you the rank of "
                (cond
                  (= @score 350) "Master Adventurer"
                  (> @score 330) "Wizard"
                  (> @score 300) "Master"
                  (> @score 200) "Adventurer"
                  (> @score 100) "Junior Adventurer"
                  (> @score 50)  "Novice Adventurer"
                  (> @score 25)  "Amateur Adventurer"
                  :else          "Beginner")
                "."))
  @score)

;;; ---------------------------------------------------------------------------
;;; V-WALK — ZIL: ROUTINE V-WALK
;;; Exit types: keyword (go), string (blocked), map {:to :room :if :flag}
;;; ---------------------------------------------------------------------------

;;; Shared move helper: move to dest, check grue (dark→dark), call arrive!,
;;; print "dark place" msg (lit→dark), score. Returns :quit on grue, :turn on success.
;;; ZIL GOTO order (gverbs.zil:2094-2120): update lit → grue check → M-ENTER → show room.
;;; Known deviation: "You have moved into a dark place." prints after arrive! (not before).
(defn- do-move! [dest]
  (let [was-lit @lit]
    (reset! here dest)
    (if (and (not was-lit) (not (lit?)) (< (rand) 0.8))
      (jigs-up "Oh, no! A lurking grue slithered into the room and devoured you!")
      (do (arrive!)
          (when (and was-lit (not @lit))
            (println "You have moved into a dark place."))
          (score-obj dest)
          :turn))))

(defn v-walk [direction]
  (let [exit (get-in (get-room @here) [:exits direction])]
    (cond
      ;; No exit — grue risk if currently in darkness (gverbs.zil:1560-1578)
      (nil? exit)
      (if (and (not @lit) (< (rand) 0.8))
        (jigs-up "Oh, no! You have walked into the slavering fangs of a lurking grue!")
        (println "You can't go that way."))

      (string? exit)
      (println exit)

      ;; ZIL GOTO order: M-ENTER → SCORE-OBJ → V-FIRST-LOOK (room description).
      ;; arrive! combines M-ENTER and description, so score-obj fires after both.
      ;; Exact ZIL order (whisper before description) would require splitting arrive!.
      (keyword? exit)
      (do-move! exit)

      ;; conditional on a global flag: {:to :room :if :flag [:else "msg"]}
      ;; :else is optional — defaults to "You can't go that way."
      (and (map? exit) (:if exit))
      (if (get-in @world [:flags (:if exit)])
        (do-move! (:to exit))
        (println (or (:else exit) "You can't go that way.")))

      ;; conditional on an object's :openbit: {:to :room :if-open :obj-key [:else "msg"]}
      ;; on failure: :else string if present, else "The [desc] is closed."
      ;; Invisible objects (e.g. trap door before rug is moved) don't
      ;; reveal themselves in the blocked message — ZIL falls through to
      ;; "You can't go that way."
      (and (map? exit) (:if-open exit))
      (let [obj (get-object (:if-open exit))]
        (if (flag? obj :openbit)
          (do-move! (:to exit))
          (if (flag? obj :invisible)
            (println "You can't go that way.")
            (println (or (:else exit) (str "The " (:desc obj) " is closed.")))))))))
