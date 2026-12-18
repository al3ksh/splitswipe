#!/system/bin/sh
# splitswipe v7.5
# Ekran główny: swipe w dół z GÓRNEJ połowy -> panel powiadomień, z DOLNEJ -> Finder (natywnie, Home Up).
# Jak: gdy palec w górnej połowie zjedzie ~14 px w dół, wirtualny ekran dotykowy (uinput) przykłada
# "dłoń" w miejscu palca. System traktuje to jako nowe urządzenie i wysyła launcherowi CANCEL,
# zanim ten zacznie animację Findera. Potem otwieramy panel.
# v7: stan "czy to ekran główny" sprawdza osobny wątek tuż po każdym puszczeniu palca i zmianie fokusu
#     (seria pomiarów co ~0,1 s), a ekran główny liczy się już w trakcie animacji powrotu
#     (np. zamykanie Findera), a nie dopiero po jej końcu. Zapisy stanu są atomowe.
# v7.5: logowanie bez uruchamiania procesów (CANCEL dociera szybciej), czekanie na ekran główny w tle
#     (wątek gestów nigdy nie stoi), rezygnacja, gdy palec zdążył się podnieść.
#   sh splitswipe.sh                   - start (prawdziwy ekran, event8)
#   sh splitswipe.sh stop              - stop
#   sh splitswipe.sh run DEV XMAX YMAX - test z innym urządzeniem wejściowym
DIR=/data/local/tmp
PIDF=$DIR/splitswipe.pid
LOG=$DIR/splitswipe.log
HOMEF=$DIR/ss.home      # "H S": H=1 widać ekran główny (lub właśnie się pojawia), S=1 stan ustalony
FOCF=$DIR/ss.focus      # 1 = fokus ma launcher, S = panel / ekran blokady, 0 = coś innego
PREVF=$DIR/ss.prev      # stan ekranu głównego w chwili otwarcia panelu
UPF=$DIR/ss.up          # numer ostatniego puszczenia palca
if [ "$1" = stop ]; then
  [ -f $PIDF ] && kill -- -$(cat $PIDF) 2>/dev/null; rm -f $PIDF; echo stopped; exit 0
fi
DEV=/dev/input/event8; XMAX=4095; YMAX=4095
[ "$1" = run ] && { DEV=$2; XMAX=$3; YMAX=$4; }
SPLIT=0.7       # granica: górne 70% -> panel, dolne 30% -> Finder
MINDY=0.006     # ~14 px w dół -> decyzja (launcher przejmuje gest dopiero dalej)
ANG=1.0         # w dół co najmniej tyle razy bardziej niż w bok (1.0 = 45°, kciuk po skosie też)
MAXT=0.45       # tylko szybki ruch (przytrzymanie = 500 ms, wtedy przesuwanie ikon)
HSLOP=${SSHSLOP:-150} # px w bok, zanim ruch w dół zacznie przeważać = launcher przewija stronę -> gest zostaje jego
TOPFR=0.05      # pasek stanu (112 px) - tam zostaje systemowe ściąganie
SCHED="0.06 0.05 0.06 0.08 0.12 0.2 0.3 0.4"  # odstępy pomiarów po puszczeniu palca (+ ~35 ms na pomiar)
SCHEDF="0.02 0.06 0.08 0.12 0.2 0.3"         # ... po przejściu fokusu na launcher (ekran już stoi)
MINCHK=3        # tyle pomiarów zawsze, zanim seria może się skończyć na stanie ustalonym
echo $$ > $PIDF
# czas w logu bez uruchamiania procesów (date/cut kosztują kilka ms, a liczy się każda ms)
TZS=$(date +%z); TZO=$(( ${TZS%??} * 3600 )); typeset -Z2 lH lM lS
log() { lt=$EPOCHREALTIME; ld=$(( (${lt%.*} + TZO) % 86400 )); lu=${lt#*.}
  lH=$((ld / 3600)); lM=$((ld % 3600 / 60)); lS=$((ld % 60)); echo "$lH:$lM:$lS.${lu%???} $*" >> $LOG; }
echo "$(date) start v7.5 pid $$ dev $DEV" >> $LOG

abs() { echo "{\"code\":$1,\"info\":{\"value\":0,\"minimum\":0,\"maximum\":$2,\"fuzz\":0,\"flat\":0,\"resolution\":0}}"; }
REG="{\"id\":2,\"command\":\"register\",\"name\":\"splitswipe-cancel\",\"vid\":4660,\"pid\":22138,\"bus\":\"i2c\",\"configuration\":[{\"type\":100,\"data\":[1,3]},{\"type\":101,\"data\":[330,325]},{\"type\":103,\"data\":[47,53,54,55,57]},{\"type\":110,\"data\":[1]}],\"abs_info\":[$(abs 47 9),$(abs 53 1079),$(abs 54 2339),$(abs 55 2),$(abs 57 65535)]}"
inj() { echo "{\"id\":2,\"command\":\"inject\",\"events\":[$1]}"; }
# dłoń w miejscu palca: dotyk -> palm (= CANCEL dla launchera) -> puszczenie; potem panel
fire() {   # x y start_y ms [ile czekano]
  inj "3,47,0, 3,57,1, 3,55,0, 3,53,$1, 3,54,$2, 1,330,1, 1,325,1, 0,0,0"
  inj "3,55,2, 0,0,0"
  inj "3,57,-1, 1,330,0, 1,325,0, 0,0,0"
  cmd statusbar expand-notifications >/dev/null 2>&1 &
  log "notif start_y=${3}px po ${4}ms${5:+, czekano $5 x 10 ms}"
}
waitfire() {   # x y start_y ms nr_gestu
  i=0
  while [ $i -lt 25 ]; do
    sleep 0.01; i=$((i+1))
    read u < $UPF; [ "$u" = "$5" ] || return            # palec już puszczony: gest zrobił swoje
    read h st < $HOMEF; read f < $FOCF
    case "$f$h$st" in
      11*) fire "$1" "$2" "$3" "$4" $i; return ;;
      0*) return ;;                                       # inne okno (aplikacja)
      101) return ;;                                      # Finder / szuflada otwarte na stałe
    esac
  done
}

setv() { echo $2 > $1.$3; mv -f $1.$3 $1; }   # atomowo: plik wartość znacznik-piszącego

# "H S": H=1 ekran główny widoczny (też w trakcie animacji powrotu), S=1 stan ustalony (nic się nie animuje)
home_state() {
  dumpsys activity com.sec.android.app.launcher 2>/dev/null | awk '
    /mHasWindowFocus=/ { f = ($0 ~ /mHasWindowFocus=true/) }
    /app:id\/home_screen/ { n = 1
      if (!f) r = "0 0"                                   # fokus jeszcze nie dotarł
      else if ($0 !~ /visibility:0,/) r = "0 1"           # Finder / szuflada otwarte
      else { a = $0; sub(/.*alpha:/, "", a); s = $0; sub(/.*scale: /, "", s); a += 0; s += 0
             if (a >= 1 && s >= 1) r = "1 1"
             else if (a >= 0.1 && s >= 0.84) r = "1 0"   # ekran główny właśnie wraca
             else r = "0 0" }                             # właśnie znika / jeszcze go nie widać
      exit }
    END { print (n ? r : "0 0") }'
}

# wątek pomiarów: każda linia na wejściu = "coś się zmieniło" -> seria pomiarów; poza tym co 5 s
poller() {
  q=; c=0
  while :; do
    if [ -n "$q" ]; then set -- $q; t=$1; shift; q="$*"; else t=5; fi
    read -t $t k; r=$?
    if [ $r = 0 ]; then case $k in f) q=$SCHEDF ;; *) q=$SCHED ;; esac; c=0; continue; fi
    [ $r -gt 128 ] || exit 0                              # koniec wejścia
    # bez fokusu nic nie zapisujemy: zero wpisał już wątek fokusu, a spóźniony zapis zera
    # mógłby nadpisać stan przywrócony przy powrocie z panelu
    st="0 1"; read f < $FOCF
    if [ "$f" = 1 ]; then st=$(home_state); read f < $FOCF
      if [ "$f" = 1 ]; then setv $HOMEF "$st" p; else st="0 1"; fi; fi   # fokus uciekł w trakcie
    c=$((c+1)); [ "${st#* }" = 1 ] && [ $c -ge $MINCHK ] && q=
    [ -n "$SSDEBUG" ] && log "POLL $st c=$c"
  done
}

# stan początkowy
setv $HOMEF "0 0" i; setv $PREVF "0 0" i; echo 0 > $UPF
case "$(dumpsys window 2>/dev/null | grep -m1 mCurrentFocus)" in
  *com.sec.android.app.launcher/*) setv $FOCF 1 i ;;
  *NotificationShade*) setv $FOCF S i ;;
  *) setv $FOCF 0 i ;;
esac

{
  echo init
  # zmiany fokusu na bieżąco (otwarcie aplikacji, panel, ekran blokady, połączenie...)
  # Panel (i ekran blokady - to to samo okno) nie zmienia launchera pod spodem: po powrocie z panelu
  # od razu przywracamy stan sprzed jego otwarcia, a pomiar tylko to potwierdza.
  read last < $FOCF     # 1 = launcher, S = panel, 0 = coś innego
  logcat -b events -v brief -T 1 'input_focus:I' '*:S' 2>/dev/null | while read -r line; do
    case "$line" in
      *"Focus entering"*com.sec.android.app.launcher/*)
        p=-; case $last in S) read p < $PREVF; setv $HOMEF "$p" w ;; 0) setv $HOMEF "0 0" w ;; esac
        setv $FOCF 1 w; echo f; last=1
        [ -n "$SSDEBUG" ] && log "FOCUS launcher (z panelu: $p)" ;;
      *"Focus entering"*NotificationShade*)
        case $last in 1) read p < $HOMEF; setv $PREVF "$p" w ;; S) ;; *) setv $PREVF "0 1" w ;; esac
        setv $FOCF S w; setv $HOMEF "0 0" w; last=S
        [ -n "$SSDEBUG" ] && { read p < $PREVF; log "FOCUS panel (przed: $p)"; } ;;
      *"Focus entering"*) setv $FOCF 0 w; setv $HOMEF "0 1" w; last=0
        [ -n "$SSDEBUG" ] && log "FOCUS ${line##*Focus entering }" ;;
    esac
  done &
  exec 4>&1   # fd 4 -> wątek pomiarów

  getevent -t $DEV | awk -v dbg=${SSDEBUG:-0} -v ang=$ANG -v hslop=$HSLOP -v mindy=$MINDY -v half=$SPLIT -v maxt=$MAXT -v topfr=$TOPFR -v xmax=$XMAX -v ymax=$YMAX '
  function hex(s,  i,n) { n=0; s=tolower(s)
    for (i=1;i<=length(s);i++) n=n*16+index("0123456789abcdef", substr(s,i,1))-1
    return n }
  BEGIN { fingers=0; slot=0; ys=ymax+1; tup=-9 }
  { if (match($0, /[0-9]+\.[0-9]+\]/)) { t = substr($0, RSTART, RLENGTH-1) + 0; $0 = substr($0, RSTART+RLENGTH) } }
  $1=="0003" && $2=="002f" { slot=hex($3); next }
  # jądro pomija wartości, które się nie zmieniły -> pamiętamy ostatnie X/Y każdego slotu
  $1=="0003" && $2=="0035" { X[slot]=hex($3); next }
  $1=="0003" && $2=="0036" { Y[slot]=hex($3); next }
  $1=="0003" && $2=="0039" {
    if ($3=="ffffffff") {
      if (fingers>0) fingers--
      if (fingers==0 && active) { active=0; tup=t
        printf "UP %d sy=%d dy=%d dx=%d", (maxd > 0.02*ys), sy*2340/ys, dy*2340/ys, dx*1080/(xmax+1)
        if (dbg) printf " dur=%d t14=%d multi=%d horiz=%d fired=%d", (t-t0)*1000, t14, multi, horiz, fired
        printf "\n"; fflush() }
    } else {
      if (fingers==0) { active=1; multi=0; fired=0; t0=t; fslot=slot; start=1; maxd=0; t14=-1; horiz=0 }
      else multi=1
      fingers++
    }
    next }
  $1=="0000" && $2=="0000" && active {
    ex=X[fslot]+0; ey=Y[fslot]+0
    if (start) { sx=ex; sy=ey; start=0; if (dbg) { printf "DOWN x=%d y=%d\n", sx*1080/(xmax+1), sy*2340/ys; fflush() } }
    dy=ey-sy; dx=ex-sx; if (dx<0) dx=-dx
    dxp=dx*1080/(xmax+1); dyp=dy*2340/ys
    if (!fired && dxp >= hslop && dxp >= dyp) horiz=1
    ad=dy; if (ad<0) ad=-ad; if (dx>ad) ad=dx; if (ad>maxd) maxd=ad
    if (t14<0 && dy > mindy*ys) t14=(t-t0)*1000
    # kierunek liczony w pikselach (surowe osie X i Y mają różne skale!)
    if (!fired && !multi && !horiz && sy >= topfr*ys && sy < half*ys && dy > mindy*ys && dy*2340/ys > ang*dx*1080/(xmax+1) && t-t0 < maxt) {
      printf "SWIPE %d %d %d %d %d\n", ex*1080/(xmax+1), ey*2340/(ymax+1), sy*2340/(ymax+1), (t-t0)*1000, (t0-tup)*1000; fflush(); fired=1 }
  }
  ' | {
    echo "$REG"
    ups=0
    while read kind a b c d e; do
      case $kind in
        SWIPE)
          read h st < $HOMEF; read f < $FOCF
          if [ "$h$f" = 11 ]; then fire "$a" "$b" "$c" "$d"
          # panel się zwija (fokus zaraz wróci do launchera) albo ekran główny właśnie wraca
          # po zamknięciu Findera/szuflady -> czekamy w tle, wątek gestów leci dalej
          elif [ "$f" = S ] || { [ "$f$st" = 10 ] && [ "${e:-9999}" -lt 400 ]; }; then
            waitfire "$a" "$b" "$c" "$d" $ups &
          fi
          [ -n "$SSDEBUG" ] && log "SWIPE x=$a y=$b start=$c po=${d}ms od_puszczenia=${e}ms stan=$h,$st fokus=$f" ;;
        UP)
          echo u >&4; ups=$((ups+1)); echo $ups > $UPF
          read h st < $HOMEF; setv $HOMEF "$h 0" u          # do pierwszego pomiaru: stan nieustalony
          [ -n "$SSDEBUG" ] && log "UP $a $b $c $d $e" ;;
        DOWN)
          [ -n "$SSDEBUG" ] && { read h st < $HOMEF; read f < $FOCF; log "DOWN $a $b stan=$h,$st fokus=$f"; } ;;
      esac
    done
  } | uinput /dev/stdin >> $DIR/splitswipe.uilog 2>&1
} | poller
