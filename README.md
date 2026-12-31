# Zendure planner — Android-prototype

Prototype dat **plant, toont, de Zendure uitleest en (sinds v9) de accu
automatisch aanstuurt** volgens het plannerplan, via een foreground
service die ook met scherm uit doorloopt. Op Vandaag staan drie
modusknoppen: opladen tot max SOC, ontladen tot min SOC en automatische
aansturing (app-plan). Tabbladen **Vandaag | Morgen | Tests | Instellingen** onderaan, licht thema
(gebroken wit, warme/rustige kleuren), vier even grote blokken bovenaan.
Grafieken altijd volledige kalenderdag 00:00-24:00 (kwartierresolutie);
het plan wordt gerekend vanaf nu (met gemeten SOC) tot morgen 24:00 en
over de twee dagtabbladen verdeeld. Mockup: `zendure-dashboard-v6.png`.

Conventie in alle grafieken (v4/v6): **verwacht/gepland = gestippeld**
(lijn) of licht (staven), **werkelijk = dik doorgetrokken** (lijn) of
vol (staven).
Op Vandaag breken de lijnen bij "nu": werkelijk alleen t/m nu, verwacht/
gepland alleen vanaf nu. Morgen is alles verwacht/gepland (gestippeld).
Alleen de prijsgrafiek toont de hele dag (prijzen zijn vooraf bekend),
met nu-lijn.

1. **Verbruik & zon** — verwacht verbruik (terracotta) + verwachte
   zonneopbrengst (amber), gestippeld vanaf nu; werkelijk doorgetrokken
   t/m nu (zie zon-meting hieronder)
2. **Kwartierprijs** — blauwe trap hele dag, met goedkoopste/duurste
   annotatie; morgenprijzen meestal vanaf ~13:00, daarvoor toont Morgen
   een melding en nog geen laadplan
3. **Plan laden/ontladen** — één gecombineerde gestippelde planlijn
   vanaf nu (v6): blauw = laden uit net, groen = laden uit zon,
   terracotta = ontladen (negatief), en waar niets gepland is loopt de
   lijn neutraal grijs op de **nullijn** in plaats van te verdwijnen
   (alleen buiten de planhorizon is er een gat). SOC is **staven vanaf
   de nullijn** met uitgelijnde assen: 0% SOC ligt exact op 0 W en
   100% bovenaan het positieve deel (linkeras -900..900 W, rechteras
   effectief -100..100%, labels 0-100%). Geplande SOC = lichte teal
   staven vanaf nu, werkelijke SOC = volle, smallere teal staven t/m
   nu; staven staan achter de lijnen. Werkelijk accuvermogen blijft
   een dikke doorgetrokken lijn t/m nu

## Installeren (sideload)

1. Kopieer de APK naar de oude telefoon.
2. Open het bestand en sta installatie uit deze bron toe als Android daarom vraagt.
3. Open de app "Zendure planner" (minSdk 23 / Android 6+).

**Updaten vanaf v1-v7:** installeer `zendure-planner-prototype-v8.apk`
gewoon over de oude versie heen (niet eerst verwijderen). Zelfde
pakketnaam (`nl.daan.zendureplanner`), zelfde ondertekening (fingerprint
geverifieerd identiek aan v7) en zelfde SharedPreferences ("planner"),
dus Zonneplan-login, IP-adressen en instellingen blijven behouden
(nieuwe key in v8 alleen `zendure_sn`, het serienummer voor de tests).
versionCode 8 / versionName 0.8-tests.

## Instellingen (tabblad Instellingen)

- **IP-adres Zendure** (numeriek): lokale zenSDK-API uitlezen
  (`GET http://<ip>/properties/report`, minimale headers). Voorbereiding:
  1. Reserveer in de router een vast IP-adres voor de SolarFlow (DHCP-reservering
     op MAC-adres), zodat het adres niet verandert.
  2. Zet de lokale API aan: voeg in de Zendure-app **HEMS** toe en verlaat
     daarna de app (officiële zenSDK-instructie; onder EN 18031 staat HTTP
     standaard uit). Let op: HEMS/ZENKI van Zendure zelf kan dan ook gaan
     sturen — voor alleen uitlezen is dat onschuldig, maar zodra deze app
     gaat aansturen moet er maar één controller actief zijn (bijv. "Add to
     HEMS" voor het apparaat uitzetten, zoals de HA-integraties adviseren).
  3. Vul het IP-adres in de app in en druk op **Verbinding testen (Zendure)**.
     Bij succes zie je "Verbonden: SOC x%, y W laden/ontladen, …". De
     Accu-chip toont dan echte SOC + actueel vermogen, de statusregel toont
     "Zendure: verbonden, …, bijgewerkt HH:MM:SS", en de planner gebruikt de
     gemeten SOC als start-SOC (zichtbaar in de samenvatting:
     "Start-SOC plan: x% (gemeten via Zendure)"). Zonder verbinding valt de
     planner terug op de start-SOC-instelling. Verversing: bij openen, via
     de vernieuwknop en elke 45 s zolang de app open is.
- **IP-adres P1-meter** (numeriek): live netvermogen + actuals-logging.
  De HomeWizard lokale API (`http://<ip>/api/v1/data`) weigert browser-headers;
  de app stuurt minimale headers.
- **IP-adres zonne-meter (HomeWizard)** (numeriek, v5): de Wi-Fi kWh-meter
  in de meterkast op de zonnepanelengroep, voor de **echte zonopbrengst**
  op tabblad Vandaag. Zelfde lokale API als de P1
  (`GET http://<ip>/api/v1/data`, `active_power_w` positief = opbrengst;
  kWh-meter ondersteund volgens de HomeWizard API-documentatie,
  api-documentation.homewizard.com/docs/v1/measurement/). Koppelen:
  1. Zet in de HomeWizard-app de **Lokale API** aan voor deze meter
     (Instellingen > Apparaten > meter > Lokale API).
  2. Reserveer het IP-adres in Google Wifi (Google Home > Wifi >
     netwerkinstellingen > Geavanceerd netwerken > DHCP-IP-reserveringen;
     de meter kan onder een generieke naam/MAC in de lijst staan).
  3. Vul het IP in de app in en druk op **Verbinding testen (zonne-meter)**.
     Bij succes: "Verbonden: nu x W zonopbrengst" en de statusregel toont
     "Zonne-meter: verbonden, nu x W opbrengst". Polling elke 5 s,
     kwartierlogging hooguit elke 30 s zolang de app open is.
- **Locatie + panelen**: default Huis ter Heide (52.12, 5.28), 3,6 kWp
  (9 × 400 Wp), helling 35°, azimuth 0 (zuid, Forecast.Solar-conventie:
  -90 = oost, 90 = west). Pas aan naar de echte paneelspecificaties.
- **Start-SOC / minimum-SOC**: default 50% / 10%.
- **Teruglevering**: ct/kWh onder de importprijs; default 0 (terugleverwaarde
  gelijk aan importprijs, zoals bij saldering). Later instelbaar voor de
  situatie na saldering.
- **Minimale prijs-spreiding voor netladen (ct)** (v6): default 20.
  Netladen alleen als het beste latere ontlaadtarief meer dan deze
  drempel hoger is dan het laadtarief. Wordt geklemd op 0-100;
  ongeldige invoer houdt de vorige waarde (het veld toont na opslaan
  wat er echt opgeslagen is). De Beslissing-kaart toont de ingestelde
  drempel.
- **Zonneplan-login**: e-mailadres invullen, code aanvragen, code uit de mail
  invullen. Daarna haalt de app echte Zonneplan-kwartierprijzen (all-in).
  Vóór login toont de app indicatieve EnergyZero-kwartierprijzen, duidelijk
  gelabeld als "niet Zonneplan".

## Aansturing (v9)

Live bewezen op 31 dec 2026 (v8-tests): `POST /properties/write` werkt
(HTTP 200), laden 100/200 W stabiel, een setpoint **vervalt niet binnen
10 minuten** zonder verversing, ontladen bij SOC 9% levert 0 W
(BMS/minSoc begrenst), en met HEMS aan worden commando's genegeerd —
met HEMS uit volgt de accu ze exact. De eenmalige tests zijn daarom in
v9 verwijderd; het Tests-tabblad houdt alleen de verbindingstest,
noodstop, logboek en het uitvallog over.

**Modusknoppen** staan bovenaan **Vandaag** (dagelijks gebruik, geen
test): *Opladen tot max SOC*, *Ontladen tot min SOC* (beide met het
instelbare handmatige vermogen, default 800 W) en *Automatische
aansturing (app-plan)*. Handmatige modus blijft actief tot het doel
bereikt is — dan schakelt de app zelf terug naar automatisch en logt
dat — of tot je automatisch kiest. De actieve modus en status zijn
altijd zichtbaar op Vandaag en in de notificatie. Er is ook een
stopknop (0 W) en op Tests een noodstop die de aansturing uitzet.

**Regellus** (`ControlService` + `Regulator.java`, elke ~10 s):
P1 + Zendure uitlezen, setpoint bepalen, alleen sturen bij wijziging
> 20 W of verversen elke 60 s. Automatisch: plan is leidend (netladen
alleen als het plan dat zegt, dus spreiding > drempel en onvoldoende
zon); zonladen beperkt tot het werkelijke zonne-overschot; ontladen
beperkt tot het werkelijke verbruikstekort (nul-op-de-meter, geen
onnodige teruglevering); een onverwacht zonne-overschot gaat altijd
eerst de accu in. Dode band ±20 W, traag bijregelen (max 200 W stap
per cyclus zodra er gestuurd wordt), minimumtijd 60 s tussen
richtingwissels, harde cap 800 W, SOC-grenzen uit de instellingen
(min default 10%, max default 95%).

**Veiligheid in lagen:** (1) apparaatgrenzen `minSoc`/`socSet` worden
bij start en bij wijziging van instellingen persistent op de accu zelf
gezet (`smartMode:0`, schaal tienden van procenten: 100 = 10%,
950 = 95% — schaal uit open-source bronnen, nog niet live bevestigd dat
de accu ze zo overneemt; de app logt wat hij stuurt); (2) elke start
stuurt als eerste actie 0 W; (3) watchdog: P1-data of Zendure > 30 s
onbereikbaar = 0 W en pauzeren tot data terug is; (4)
afwijkingsdetectie: wijkt gemeten vermogen structureel af van het
commando (mogelijk HEMS weer aan), dan stopt de aansturing met een
melding in plaats van ertegenin te regelen; (5) stoppen van de service
stuurt 0 W.

**Foreground service + reboot:** de aansturing draait als foreground
service (notificatie met modus/setpoint/SOC), start automatisch na een
reboot als hij aan stond, en herstart via START_STICKY als Android hem
doodt. Zet batterij-optimalisatie voor de app uit (knop bij
Instellingen) om doden te voorkomen. Eerste gebruik: installeer over
v8 heen, laat HEMS uit staan, zet batterij-optimalisatie uit, kies op
Vandaag een modus en sta notificaties toe.

**Uitvallog** (Tests-tabblad): de service schrijft elke minuut een
hartslag weg; bij elke start wordt een gat > 2 min als uitval gelogd
met duur, plus de startreden (handmatig/reboot/crash-herstart/
watchdog). Crashes worden met stacktrace weggeschreven vóór de app
sterft. Tellers: starts/herstarts/crashes/totale uitvaltijd over de
laatste 7 en 30 dagen, laatste 20 gebeurtenissen, deelknop.

Commando's: `POST /properties/write` met
`{"sn":<serienummer>,"properties":{...}}` (laden `smartMode:1, acMode:1,
outputLimit:0, inputLimit:<W>`; ontladen `acMode:2, inputLimit:0,
outputLimit:<W>`; idle `acMode:2`, beide limieten 0; grenzen
`smartMode:0, minSoc:<tienden>, socSet:<tienden>`). Serienummer komt
uit het `sn`-veld van `/properties/report` (live bevestigd aanwezig).
**Nog live te verifiëren:** of de accu minSoc/socSet in tienden
overneemt zoals gestuurd, en hoe de foreground service zich houdt op
de oude telefoon (Android-versie, batterij-optimalisatie, reboot-start).

**Regellog (v10, alleen meten — regeling ongewijzigd):** elke regellus
(~10 s) tijdens actieve aansturing (automatisch én handmatig) wordt als
CSV-regel vastgelegd in `regellog-YYYY-MM-DD.csv` in de app-bestandsmap,
rollend 7 dagen bewaard, oudere bestanden automatisch verwijderd.
Kolommen: `timestamp_ms,datetime,mode,active,p1_net_w,solar_w,
solar_source,setpoint_w,battery_w,soc_pct`. Tekens: `p1_net_w` positief
= afname, negatief = teruglevering; `setpoint_w`/`battery_w` positief =
laden; `solar_w` = productie (zonmeter meldt teruglevering negatief,
dus productie = `-active_power_w`, kan 's nachts licht negatief zijn;
`solar_source` = `meter`/`zendure`/`none`). `active=0` markeert
watchdog-pauzecycli. Schrijven gebeurt gebufferd op een eigen thread
(flush elke ~60 s en bij stoppen service); ook de zonmeter-uitlezing
voor het log zit op die thread, zodat loggen de regellus nooit
vertraagt en logfouten de aansturing nooit breken. Op het
Tests-tabblad staat een samenvatting over de laatste 24 uur en vandaag
(alleen actieve cycli: aantal cycli, gemiddelde absolute afwijking van
nul, import-/export-Wh geïntegreerd over cyclusduur met max 60 s per
stap, % cycli binnen ±50 W, gemiddelde SOC) en deelknoppen voor de CSV
van vandaag en gisteren. Delen loopt via een eigen minimale
ContentProvider (`RegellogProvider`, authority
`nl.daan.zendureplanner.regellog`) omdat androidx FileProvider niet in
de handmatige build zit; alleen `regellog-*.csv` is deelbaar, met
tijdelijke leesrechten per intent. Doel: nulmeting van het
regelgedrag (live pendelt het P1-net ±150 W door regelvertraging)
vóór tuning zoals snellere lus of zonmeter-feedforward.

## Planner-regels

Accu: 5,1 kWh, max 800 W laden/ontladen, round-trip efficiency 80%,
gemodelleerd als laadefficiëntie 0,8 en ontlaadefficiëntie 1,0
(1 kWh laden → 0,8 kWh opgeslagen → 0,8 kWh ontladen).

1. **Zonne-overschot gaat altijd eerst de accu in** (tot 800 W en tot vol),
   ook als terugleveren rekenkundig beter zou zijn. Rest = teruglevering.
2. **Netladen alleen als** de verwachte zon onvoldoende is om de accu te
   vullen én de spreiding tussen laad- en beste latere ontlaadtarief
   groter is dan de **ingestelde drempel** (default 20 ct, instelbaar
   bij Instellingen). De toets is letterlijk op het tariefverschil;
   de werkelijke kosten rekenen met de RTE door. Anders: niets doen.
3. **Ontladen** dekt verbruikstekort, bij voorkeur in de duurste kwartieren.

Implementatie: dynamisch programmeren over SOC-stappen van 0,01 kWh,
kostenminimalisatie met importprijs, terugleverwaarde en een eindwaarde
per opgeslagen kWh (gemiddelde horizonprijs), zodat de accu aan het einde
van de horizon niet tegen een lage prijs leeggetrokken wordt. De
Beslissing-kaart toont de gevonden spreiding en de reden van het plan.

## Aannames en beperkingen

- **Verbruiksprofiel**: vast profiel gedigitaliseerd uit de HomeWizard-grafiek
  van ma 21 dec 2026 (netto 10,9 kWh, genormaliseerd). Dat was netto afname
  op een winterdag met nauwelijks zon; het wordt als bruto verbruik benaderd.
  Geen weekdag/weekend-onderscheid, geen historie-inschatting (bewuste keuze
  voor dit prototype).
- **Zonneopbrengst (verwacht)**: primair **Open-Meteo** (gratis, geen
  sleutel): `global_tilted_irradiance` (W/m2 op paneelvlak, gemiddelde
  over het voorafgaande uur; azimuth 0 = zuid, -90 = oost, 90 = west,
  zelfde conventie als de instelling), uurwaarden vandaag+morgen
  geïnterpoleerd naar kwartieren, cache 1 uur. Sinds v4 als **mediaan
  per uur over drie modellen** (`knmi_seamless`, `icon_seamless`,
  `gfs_seamless`, in één request; valt een model uit of is een uurwaarde
  null, dan mediaan van de rest; bij twee waarden het gemiddelde van
  die twee). Reden: op 27 dec 2026 voorspelde het KNMI-model (default)
  292-420 W/m2 rond het middaguur bij 0-2% bewolking terwijl het de
  hele dag bewolkt was (intern inconsistent: 420 W/m2 bij 100%
  bewolking om 13:00); ICON was realistischer (piek ~303), GFS zat er
  nog boven (piek 493). Statusregel toont "Open-Meteo (mediaan 3
  modellen), geijkt op historische opbrengst".
  **Sinds v7 geijkt op Daans werkelijke opbrengst** (HomeWizard
  kWh-meter, dec 2025 - nov 2026, 2.511 kWh/jaar, piek 2.348 W):
  vermogen W = GTI x **coeff[maand][uur]** x **correctiefactor**
  (default **1,0**, instelbaar bij Instellingen; nieuwe pref-key
  `solar_correction`). De oude formule GTI x 3,6 kWp x 0,85 overschatte
  de opbrengst met ~78%; geijkt is de dag-MAE op een testset 16%
  (was 78%). Analyse: `../zon-ijking-analyse.md`.
  Fallback is Forecast.Solar; die gaf eind dec 2026 nog steeds HTTP 422
  "No PVGIS database available" (PVGIS-storing aan hun kant, al sinds v1,
  live geverifieerd 27 dec 2026) en is daarom gedegradeerd tot fallback.
  Falen beide, dan toont de statusregel beide fouten en rekent de app
  met 0 W zon (of cache als die er is).
- **Prijzen**: Zonneplan heeft geen publieke API. De app gebruikt de
  onofficiële app-API (`app-api.zonneplan.nl`) zoals pyzonneplan dat doet:
  OAuth2 + PKCE met e-mailcode, daarna
  `GET /api/connections/{uuid}/consumer-prices/charts/electricity-quarter-hourly`,
  `price_tax_included.amount` in 1e-7 EUR/kWh (all-in). Morgenprijzen zijn
  beschikbaar vanaf ~13:00; de horizon is de beschikbare prijsperiode
  (max. 24 uur) en dat staat in de samenvatting/status.
  Het Zonneplan-token staat in gewone SharedPreferences (prototype;
  later versleutelen). De API kan zonder aankondiging wijzigen.
- **Fallback-prijzen**: EnergyZero publiek
  (`public.api.energyzero.nl/public/v1/prices?energyType=ENERGY_TYPE_ELECTRICITY&date=dd-MM-yyyy&interval=INTERVAL_QUARTER`,
  `all_in_with_vat`-reeks), live geverifieerd. Indicatief, geen contractprijs.
- **Zendure-velden** (uit `properties` in `/properties/report`), geverifieerd
  tegen open-source bronnen, nog **niet live geverifieerd op Daans
  SolarFlow 2400 AC+**:
  - `electricLevel` = SOC % (ioBroker.zendure-solarflow, openHAB-community,
    evcc); fallback `packData[].socLevel` per accupack.
  - `outputPackPower` = laadvermogen de accu in (W), `packInputPower` =
    ontlaadvermogen uit de accu (W) (ioBroker: outputPackPower = charge,
    packInputPower = discharge; openHAB idem). Netto = laden − ontladen.
  - `outputHomePower` = vermogen naar huis, `gridInputPower` = netinname,
    `solarInputPower` = PV-in (zelfde bronnen).
  - `minSoc`/`socSet` in tienden van een procent (100 = 10%, 1000 = 100%;
    openHAB-voorbeeld-JSON).
  - `acMode` (1 = laden/AC-in, 2 = ontladen/AC-uit), `smartMode`,
    `inputLimit`, `outputLimit`, `packState`, `packNum`, `product`
    (officiële Zendure/zenSDK-repo + community-voorbeelden).
  Parser is defensief: ontbrekende/onbekende velden geven geen crash, de UI
  toont dan wat er wél herkend is.
- **Aansturing (v8, alleen handmatige tests)** — `POST /properties/write`
  met JSON `{"sn": "<serienummer>", "properties": {...}}` (officieel
  zenSDK). Laden: `{"smartMode":1,"acMode":1,"outputLimit":0,"inputLimit":<W>}`;
  ontladen: `{"smartMode":1,"acMode":2,"inputLimit":0,"outputLimit":<W>}`;
  idle: `acMode:2`, beide limieten 0. `smartMode:1` houdt setpoints in RAM
  i.p.v. flash (flash-slijtage bij frequente writes). Eén controller tegelijk:
  Zendure HEMS/ZENKI uitzetten voor het apparaat. Formaat en gedrag nog
  niet live geverifieerd; zie Tests-sectie hierboven.
- **Werkelijke data (actuals)**: zolang de app open is logt hij per
  kwartier het gemiddelde van SOC %, netto accuvermogen (Zendure, elke
  45 s), zonneopbrengst (`solarInputPower`) en netvermogen (P1
  `active_power_w`, hooguit elke 30 s). Opslag lokaal in
  SharedPreferences (`actuals_v1`), ouder dan 7 dagen wordt opgeruimd.
  **Werkelijke zon komt alleen uit een meting, nooit uit een
  forecast-API**. Sinds v5 primair uit de **HomeWizard zonne-meter**
  (kWh-meter op de panelengroep, `active_power_w` + = opbrengst;
  negatieve nachtruis wordt in de grafiek op 0 geklemd, de ruwe
  meting blijft gelogd). Die heeft voorrang boven Zendure
  `solarInputPower`, dat alleen telt als het ergens die dag plausibel
  > 10 W meet (panelen DC op de Zendure; bij AC-koppeling is dat veld
  0/afwezig = "niet gemeten"). P1 kan dit niet vervangen: die meet
  alleen netto netvermogen (afname min teruglevering), geen
  zonneopbrengst apart. Zonder zonmeting toont de app eerlijk
  **verbruik min zon = netvermogen - netto acculading** (kan negatief
  zijn bij zonne-overschot) als "Verbruik min zon werkelijk".
  Met zonmeting: zon-werkelijk + huisverbruik
  (net + zon - netto acculading), alleen waar alle drie de metingen
  er zijn. Kwartieren zonder meting
  (app dicht, of vóór installatie van v3) blijven een gat in de lijn;
  er wordt niets geïnterpoleerd. **Beperking: geen achtergrondservice**,
  dus actuals bestaan alleen voor uren dat de app open stond; het plan
  ververst bij openen, elke 45 s (Zendure) en via de knop.

## Bouwen

Normaal: `./gradlew :app:assembleDebug` (Gradle 8.7, AGP 8.5.2, compileSdk 34,
minSdk 23, Java 8-broncode, geen AndroidX, geen externe dependencies).
In de huidige bouwomgeving (weinig RAM) sterft de Gradle-daemon; daar is
`./build-manual.sh` gebruikt (aapt2 + javac + d8 + zipalign + apksigner met
de toolchain in `toolchain/`). Beide routes leveren dezelfde debug-APK op
`app/build/outputs/apk/debug/app-debug.apk`.

Unit-tests (planner-scenario's + parsers) staan in `app/src/test/` en zijn
gedraaid met javac + JUnit 4.13.2 (jars in `toolchain/testlibs/`):
veel zon → geen netladen; weinig zon + spreiding 36 ct → netladen in de
goedkoopste kwartieren; spreiding 14 ct → niets doen; SOC/vermogen binnen
grenzen; zonne-overschot altijd eerst de accu in; Zendure-parser
(voorbeeld-JSON uit openHAB-community, laad-/ontlaadteken, ontbrekende
velden, packData-fallback). (v3 voegde dag-splitsing/DST, prijsdag-selectie,
actuals-aggregatie/gaten/opruimen en Open-Meteo-parser toe).
26/26 groen in v4 (nu-breuk, multi-model mediaan incl. ontbrekend
model/null, zon alleen als gemeten + netto-afleiding).
30/30 groen in v5 (zonne-meter parser/aggregatie, voorrang boven
solarInputPower, verbruik-afleiding met teken, oud actuals-formaat
blijft leesbaar).
34/34 groen in v6 (spreiding 15 ct: drempel 10 -> wel netladen,
drempel 25/default 20 -> niet, beslissingstekst toont drempel;
drempel-validatie klemmen/fallback; planlijn 0 op nullijn vs NaN
buiten horizon + soorten; SOC-schaal 0% op 0 W).
36/36 groen in v7 (geijkte zon-coefficienten plausibel + correctiefactor
schaalt lineair; Open-Meteo-tests bijgewerkt naar geijkte formule).
47/47 groen in v8 (commando-JSON laden/ontladen/idle + cap toen 400 W,
SOC-vrijgave vol/leeg, verouderde-data-beslissing, afwijkingsdetectie
normaal/tweede-controller/tegengesteld/geen-respons/uitschieter,
vervalmeting incl. nooit-gestart, sn-parsing).
63/63 groen in v9 (regellus: handmatig laden/ontladen + doel bereikt,
cap 800 W, plan netladen/zonladen begrensd op overschot, ontladen
begrensd op tekort, onverwacht overschot opslaan, dode band, traag
bijregelen, richtingwissel-wachttijd, SOC-grenzen; uitvallog:
gatherkenning, tellers 7/30 dagen, round-trip; socSet/minSoc
schaalconversie + grenzen-JSON; modus-parsing).
70/70 groen in v10 (regellog: CSV round-trip incl. lege zon en
watchdog-vlag, samenvatting gem. |net|/import-/export-Wh/% binnen
±50 W/gem. SOC, alleen-actieve-cycli- en vensterfilter, gat-cap 60 s,
7-dagen-opschoning, schrijver appendt met één header).
