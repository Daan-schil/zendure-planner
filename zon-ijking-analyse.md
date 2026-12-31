# Zon-ijking analyse (27 december 2026)

## Data
- HomeWizard kWh-meter export `Kwh-2025-12-01-2026-11-30_0_rmmy.csv`:
  cumulatieve Import/Export-tellerstanden, kwartierresolutie,
  2025-12-01 t/m 2026-11-30, 35.040 rijen.
- Export-delta per kwartier = zonneopbrengst (meter op de panelengroep).
  Geen negatieve delta's, geen tellersprongen; alleen de twee DST-overgangen
  (29 mrt +75 min, 25 okt −45 min) wijken af, beide 's nachts met 0 opbrengst.
- **Jaaropbrengst: 2.511 kWh.** Import op die groep: 9,9 kWh/jaar.
- **Piek: 2.348 W** kwartiergemiddelde (23 april 2026, 14:45).
- Maandtotalen: dec 40, jan 39, feb 81, mrt 223, apr 337, mei 345,
  jun 334, jul 369, aug 315, sep 202, okt 143, nov 80 kWh.
- Weer: Open-Meteo archief-API (ERA5), uurwaarden GTI (tilt 35, azimuth 0),
  shortwave/direct/diffuse straling, bewolking, temperatuur,
  lat/lon 52.12/5.28, Europe/Amsterdam. Kwartieropbrengst geaggregeerd
  naar uur. Uitlijning getest op −1/0/+1 uur verschuiving: zelfde
  tijdstempel (verschuiving 0) gaf de beste correlatie (r=0,93).

## Modelvergelijking
Validatie: elke 4e dag als testset (92 dagen), rest als trainingsset,
zodat alle maanden in beide sets zitten. Fouten op de testset:

| Model | Bias dagtotaal | MAE per dag | MAE per uur |
|---|---|---|---|
| Oud: GTI × 3,6 kWp × 0,85 | **+77,5%** | 5,48 kWh (78%) | 238 W |
| Eén globale factor (1,73) | +0,5% | 1,54 kWh (22%) | 93 W |
| Factor per uur | +0,8% | 1,51 kWh (22%) | 92 W |
| Factor per maand | −1,7% | 1,14 kWh (16%) | 82 W |
| **Factor per maand × uur** | **−2,8%** | **1,12 kWh (16%)** | **72 W** |
| Maand × uur op shortwave i.p.v. GTI | −1,2% | 1,19 kWh (17%) | 75 W |
| Globaal + temperatuurcorrectie | nauwelijks beter dan globaal | | |

Maand×uur-factoren zijn met shrinkage (λ=5.000) naar de globale factor
getrokken waar data dun is (vroege/late uren, winter). Temperatuur- en
diffuse-straling-varianten hielpen niet meetbaar en zijn niet meegenomen.

## Gekozen formule (app v7)
`vermogen W = GTI (W/m²) × coeff[maand][uur] × correctiefactor`

- Coëfficiënten gefit op het volledige jaar, ingebakken in `Forecast.java`.
  Globale factor 1,740 W per W/m² (oud: 3,06). Maand×uur-waarden lopen
  van ~0,1 (winter, randuren) tot ~2,6 (zomerochtend).
- De oude "systeemfactor"-instelling (default 0,85) is vervangen door een
  "correctiefactor zon" met default 1,0 (nieuwe pref-key
  `solar_correction`; oude key blijft ongemoeid in de prefs staan).
- Statusregel in de app vermeldt "geijkt op historische opbrengst".

## Afgeleide paneelspecs (afleiding, geen feit)
- 2.511 kWh/jaar en piek 2.348 W passen bij grofweg **2,7–3,0 kWp**
  effectief, niet 3,6 kWp. Bij 9 panelen is dat ~300–330 Wp per paneel.
- De maand×uur-factoren zijn 's ochtends in de zomer het hoogst en zakken
  in de middag; in de winter is de ochtend juist zwak. Dat patroon past
  bij een opstelling die niet pal zuid/35° is (bijv. zuidoost of
  schaduw in de winterochtend), maar de exacte helling/richting is uit
  deze data niet eenduidig af te leiden — de coëfficiënten vangen het
  netto-effect.

## Beperkingen
- De ijking corrigeert de omrekening van instraling naar jouw panelen,
  niet de weersverwachting zelf. Op 27 december 2026 voorspelden de
  live modellen te zonnig weer; dat blijft een voorspelfout, ook met
  geijkte formule. Bovendien is het archiefweer (ERA5, achteraf) beter
  dan een live verwachting, dus de echte dagfout zal groter zijn dan
  de 16% hierboven.
- Eén jaar data: sneeuw, vervuiling en degradatie zitten in de factoren
  verwerkt zoals ze dat jaar waren.
- GTI wordt nog steeds opgevraagd met tilt 35/azimuth 0; de coëfficiënten
  compenseren het verschil met de werkelijke opstelling.
