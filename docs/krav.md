# Krav — rimfrost-framework-regel-komplettering

Detta ramverk exponerar komplettering som en Kafka-anropbar regel. En
kompletteringsförfrågan tas emot, en fullständighetskontroll utförs, och antingen skickas
svar direkt (om kompletteringen inte behövs) eller så skapas en OUL-uppgift för handläggare
och svar skickas när handläggaren markerat kompletteringen som klar.

Kraven här beskriver endast det som är implementerat i detta ramverk. Ärvda krav från
underliggande ramverk upprepas inte.

## 1. Funktionella krav

### FRKOMP-FR-01 — Mottagning och svar på kompletteringsförfrågan

- **FRKOMP-FR-01.1** Ramverket ska ta emot kompletteringsförfrågningar från en konfigurerad
  Kafka-topic.
- **FRKOMP-FR-01.2** Svar ska skickas till regelns konfigurerade svars-topic.
- **FRKOMP-FR-01.3** Vid utfallet "komplettering behövs inte" ska svaret ha `utfall = JA`.
- **FRKOMP-FR-01.4** Vid utfallet "komplettering utförd av handläggare" ska svaret ha
  `utfall = JA`. Anropande flöde ska inte behöva särskilja dessa två fall.
- **FRKOMP-FR-01.5** Vid fel ska svaret ha `utfall = ERROR` och innehålla `RegelErrorInformation`
  med felkod och felmeddelande.

### FRKOMP-FR-02 — Kompletteringskontroll

- **FRKOMP-FR-02.1** Ramverket ska tillhandahålla ett interface (`RegelKompletteringService`)
  med en metod `isKompletteringRequired()` som varje regelimplementation måste implementera.
  Metoden returnerar ett boolean värde, där true indikerar att komplettering behövs och false
  att yrkandet är komplett.
- **FRKOMP-FR-02.2** Ramverket ska utöka interfacet (`RegelKompletteringService`) med en metod
  `getPrenumerationsIdentiteter()`, som returnerar de identiteter ramverket ska
  prenumerera på hos identitet-prenumeration-tjänsten.
- **FRKOMP-FR-02.3** Metoden `getPrenumerationsIdentiteter()` ska ha en default-implementation
  som returnerar en tom lista, vilket innebär att ingen prenumeration skapas och att regelns
  beteende är oförändrat jämfört med flödet utan identitetsprenumeration.

### FRKOMP-FR-03 — Handler-flöde

- **FRKOMP-FR-03.1** Vid mottagen förfrågan ska ramverket anropa `isKompletteringRequired()` på
  regelimplementationens service-bean.
- **FRKOMP-FR-03.2** Om `isKompletteringRequired()` returnerar false ska ramverket skicka
  svar med `utfall = JA` direkt på regelns konfigurerade svars-topic utan att skapa någon
  OUL-uppgift.
- **FRKOMP-FR-03.3** Om `isKompletteringRequired()` returnerar true ska ramverket
  initiera en kompletteringsuppgift via `OulUppgiftService.createOulUppgift()` och vänta —
  inget Kafka-svar skickas i detta steg.
- **FRKOMP-FR-03.4** Om `OulUppgiftService.createOulUppgift()` kastar `OulServiceException` ska ramverket skicka ett felsvar med
  felkod `RIMFROST_OTHER`.
- **FRKOMP-FR-03.5** Om exception kastas vid läsning av handläggning ska ramverket skicka ett felsvar med
    relevant felkod.
- **FRKOMP-FR-03.6** Om exception kastas vid anrop till `isKompletteringRequired()` ska ramverket skicka ett felsvar med
  felkod `RIMFROST_OTHER`.
- **FRKOMP-FR-03.7** Om `isKompletteringRequired()` returnerar true och
  `getPrenumerationsIdentiteter()` returnerar en icke-tom lista ska ramverket registrera en
  prenumeration hos identitet-prenumeration-tjänsten via `POST /prenumerationer`, med
  `prenumerationId = handlaggningId`, de returnerade identiteterna och det konfigurerade
  `replyTo`-topic. Prenumerationen ska registreras innan OUL-uppgiften skapas.
- **FRKOMP-FR-03.8** Om skapande av prenumeration misslyckas ska ramverket skicka ett felsvar
  med felkod `RIMFROST_OTHER`. OUL-uppgiften ska inte skapas.
- **FRKOMP-FR-03.9** Ramverket ska inkludera `aktivitetId` och `handlaggningInstanceBaseUrl`
  från förfrågan med anropet till `OulUppgiftService.createOulUppgift()`.

### FRKOMP-FR-04 — Kompletteringsflöde via REST

- **FRKOMP-FR-04.1** Ramverket ska exponera `GET /{handlaggningId}` som returnerar
  den information handläggaren behöver för att registrera kompletterande uppgifter. Informationen
  hämtas via regelns implementation av `RegelKompletteringService` och returneras inpackad
  enligt FRKOMP-FR-06.
- **FRKOMP-FR-04.2** Ramverket ska exponera `PATCH /{handlaggningId}` för
  registrering av kompletterande uppgifter via regelns implementation av
  `RegelKompletteringService`.
- **FRKOMP-FR-04.3** Ramverket ska exponera `POST /{handlaggningId}/done`. Vid anrop
  ska `isKompletteringRequired()` anropas för att verifiera att yrkandet nu är komplett. Om yrkandet
  fortfarande saknar uppgifter ska HTTP 422 returneras.
- **FRKOMP-FR-04.4** Om `isKompletteringRequired()` returnerar false ska ramverket skicka svar
  med `utfall = JA` på regelns konfigurerade svars-topic.
- **FRKOMP-FR-04.5** `GET /{handlaggningId}`, `PATCH /{handlaggningId}` och `POST /done` ska returnera HTTP 500 om
  korrelationstillståndet inte kan hittas, t.ex. för att timeout redan har tömt korrelationstillståndet.
- **FRKOMP-FR-04.6** `RegelKompletteringService` ska använda en enda typparameter för
  svarsdata: samma datastruktur används både som returvärde för `readSvarData` (GET) och som
  request body för `registerSvar` (PATCH).
- **FRKOMP-FR-04.8** 404 fel vid REST-anrop för att avsluta OUL uppgift behandlas som lyckat anrop.
- **FRKOMP-FR-04.9** `PATCH /{handlaggningId}` ska svara med HTTP 500 om konflikt fel uppstår 
  vid uppdatering av handläggning.
- **FRKOMP-FR-04.10** REST-anrop mot externa tjänster ska returnera HTTP 404 om tjänsten svarar
  med `NOT_FOUND`.
- **FRKOMP-FR-04.11** REST-anrop mot externa tjänster ska returnera HTTP 400 om tjänsten svarar
  med `BAD_REQUEST`.
- **FRKOMP-FR-04.12** REST-anrop mot externa tjänster ska returnera HTTP 503 om tjänsten svarar
  med `SERVICE_UNAVAILABLE`.
- **FRKOMP-FR-04.13** REST-anrop mot externa tjänster ska returnera HTTP 500 vid övriga fel.

### FRKOMP-FR-05 — Kontroll av skyddad identitet (SID)

- **FRKOMP-FR-05.1** Innan läsning, uppdatering och avslut av uppgift kopplad till handläggningsärende
  så ska ramverket kontrollera om någon av handläggningsärendets individer har skyddad identitet via
  SID-tjänsten.
- **FRKOMP-FR-05.2** Individerna hämtas från `handlaggning.yrkande().rollerIYrkande()` och
  skickas i en `POST /sid/status`-förfrågan till SID-tjänsten.
- **FRKOMP-FR-05.3** Om en eller flera individer har skyddad identitet och handläggaren saknar
  SID-rättigheter ska ramverket returnera HTTP 403 och den efterfrågade operationen ska inte utföras.
- **FRKOMP-FR-05.5** SID-kontrollen ska ingå i ramverket och gälla automatiskt för alla
  regelimplementationer utan kodändringar.
- **FRKOMP-FR-05.6** Om en eller flera individer har skyddad identitet och handläggaren saknar
  SID-rättigheter ska ramverket ta bort tilldelningen av OUL-uppgiften
  innan HTTP 403 returneras, via `tryUnassignOulUppgift` som tillhandahålls av
  `rimfrost-framework-regel-oul`, så att uppgiften återgår till otilldelat läge och kan tilldelas
  handläggare med SID-rättigheter.
- **FRKOMP-FR-05.7** Unassign ska alltid försökas oavsett om uppgiften är tilldelad eller inte —
  OUL-tjänsten förväntas hantera anropet korrekt i båda fallen. Om inget uppgifts-ID finns lagrat
  för handläggningsärendet (t.ex. vid en oväntad timingrelaterad situation) ska unassign-försöket
  hoppas över utan fel — HTTP 403 ska ändå returneras.
- **FRKOMP-FR-05.8** Fel vid unassign av OUL-uppgiften ska loggas men ska inte påverka det
  returnerade HTTP 403-svaret. `tryUnassignOulUppgift` hanterar loggning och sväljer felet internt.
- **FRKOMP-FR-05.9** Om SID detekteras ska ramverket kontrollera om den inloggade handläggaren har
  SID-rättigheter via `PermissionsAdapter.hasSidPermission()`. Handläggarens identitet (`typId`
  och `varde`) ska hämtas via `UserIdentityHolder.getIdentity()`, som håller den identitet som sparats av
  `UserIdentityFilter` (FRKOMP-FR-08.2). Identiteten skickas till behörighetstjänsten som `anvandare: {typId, varde}`
  (adapter-permissions 0.1.0, permissions-openapi 1.0.0).
- **FRKOMP-FR-05.10** Om handläggaren har SID-rättigheter ska den efterfrågade operationen utföras utan begränsning.
- **FRKOMP-FR-05.11** *(ej testbar — konfigurationskrav)* Ramverket ska läsa adressen till SID-tjänsten från property `sid.api.base-url`.
- **FRKOMP-FR-05.12** *(ej testbar — konfigurationskrav)* Ramverket ska läsa adressen till behörighetstjänsten från property `permissions.api.base-url`.
- **FRKOMP-FR-05.13** *(ej testbar — konfigurationskrav)* Ramverket ska läsa adressen till identity-tjänsten från property `quarkus.rest-client.identity-api.url`.

### FRKOMP-FR-06 — Informationsaccessdata i GET-svaret

En BFF som visar regelns data ska kunna publicera ett informationsaccess-event enligt
`rimfrost-service-informationsaccess-asyncapi`. Eventet ska ange
handläggare, processinstans, uppgiftsinstans, uppgiftsspecifikation, tidpunkt och den data
som visas i GUI:t. Individerna listas inte separat, eftersom personuppgifterna finns i den
data som visas. Processinstansen anges med `handlaggningId`, som BFF:en redan har, tillsammans
med `uppgiftId`. Svaret bär därför den data som BFF:en inte själv har (FKPOC-1103).

- **FRKOMP-FR-06.1** `GET /{handlaggningId}` ska returnera ett objekt, en container, med två
  fält: `data` med regelns eget svar oförändrat, och `informationsaccess` med
  informationsaccessdata. Fältet `data` är det som BFF:en lägger i eventets
  `visadInformation`.
- **FRKOMP-FR-06.2** `informationsaccess.uppgiftId` ska vara OUL-uppgiftens id från lagrad
  korrelationsdata. Det anger uppgiftsinstansen. Om korrelationsdata saknas ska ramverket
  returnera HTTP 500, eftersom uppgiften inte kan identifieras utan den.
- **FRKOMP-FR-06.3** `informationsaccess.regelId` och `informationsaccess.regelVersion` ska hämtas
  från regelns `config.yaml`.
- **FRKOMP-FR-06.4** Containern ska bara returneras när SID-kontrollen har passerat.
- **FRKOMP-FR-06.5** `informationsaccess.anvandare` ska vara den inloggade handläggarens
  identitet (`typId` och `varde`), som ramverket hämtar ur anropets token. Då behöver
  BFF:en inte själv tolka token.

### FRKOMP-FR-07 — Utility för kontroll av access till uppgift

- **FRKOMP-FR-07.1** Ramverket ska definiera en utility som kan användas vid förfrågan till
  REST-endpoints för att kontrollera att handläggare har rätt att arbeta med en uppgift.
  Om handläggaren inte har rätt att jobba med uppgiften så ska HTTP 403 returneras som svar.
- **FRKOMP-FR-07.2** Kontrollen ska verifiera att handläggaren är tilldelad som ansvarig för uppgiften.
- **FRKOMP-FR-07.3** SID kontroll enligt FRKOMP-FR-05 ska utföras som del av kontrollen för att säkerställa att handläggaren har rätt att se uppgiften.
- **FRKOMP-FR-07.4** Kontrollen ska returnera så snabbt som möjligt. Om kontroll av tilldelning misslyckas ska inte kontroll av SID göras.
- **FRKOMP-FR-07.5** Om handläggarens identitet saknas i UserIdentityHolder eller om UserIdentityHolder inte är tillgänglig så ska HTTP 401 returneras.

### FRKOMP-FR-08 — Kontroll av identitet vid REST förfrågan

- **FRKOMP-FR-08.1** Användarens identitet ska verifieras vid REST förfrågan via `IdentityAdapter.getIdentity()`. Om identity-tjänsten svarar med 401 så ska HTTP 401 returneras. Övriga fel ska hanteras enligt FRKOMP-FR-04.10 till FRKOMP-FR-04.13.
- **FRKOMP-FR-08.2** Om användarens identitet kunde verifieras så ska den sparas till UserIdentityHolder för att enkelt kunna återanvändas utan att en ny förfrågan till identity-tjänsten ska behövas.

### FRKOMP-FR-09 — Skicka processvy-länk till OUL

- **FRKOMP-FR-09.1** När ramverket bygger `OulUppgiftSpec` ska regelanropets `processvyUrl` skickas
  med, på samma sätt som `aktivitetId` redan skickas med.
- **FRKOMP-FR-09.2** `processvyUrl` är valfri. Ett regelanrop utan `processvyUrl` skapar en
  OUL-uppgift som vanligt, men utan processvy.

### FRKOMP-FR-10 — Identitetsprenumeration

Ramverket ska hantera livscykeln för prenumerationer hos identitet-prenumeration-tjänsten.
En prenumeration används för att ta emot notifikationer när identitetsdata för yrkandets
individer förändras av en extern källa, så att kompletteringen kan avslutas automatiskt
utan handläggaråtgärd. Flödet aktiveras endast om regelns implementation av
`getPrenumerationsIdentiteter()` (FRKOMP-FR-02.2) returnerar en icke-tom lista.

- **FRKOMP-FR-10.1** Ramverket ska avregistrera prenumerationen via
  `DELETE /prenumerationer/{prenumerationId}` när kompletteringen är klar — oavsett om
  detta sker via händelsestyrd väg (FRKOMP-FR-11) eller via REST-flödet (FRKOMP-FR-04).
  `prenumerationId` är lika med `handlaggningId`.
- **FRKOMP-FR-10.2** 404-svar vid avregistrering av prenumeration ska behandlas som lyckat
  anrop — prenumerationen kan redan ha avregistrerats.
- **FRKOMP-FR-10.3** Fel vid avregistrering av prenumeration ska loggas men ska inte avbryta
  det övriga flödet och ska inte påverka utsänt Kafka-svar.
- **FRKOMP-FR-10.4** *(ej testbar — konfigurationskrav)* Ramverket ska läsa adressen till
  identitet-prenumeration-tjänsten från property `identitetprenumeration.api.base-url`.
- **FRKOMP-FR-10.5** *(ej testbar — konfigurationskrav)* Ramverket ska läsa det `replyTo`-topic
  dit identitet-prenumeration-tjänsten ska publicera `IdentitetUppdateradEvent` från property
  `identitetprenumeration.reply-to-topic`. Samma topic konfigureras som inkommande Kafka-kanal
  för mottagning av dessa event (FRKOMP-FR-11).

### FRKOMP-FR-11 — Mottagning av IdentitetUppdateradEvent

Ramverket ska kunna ta emot `IdentitetUppdateradEvent` och, om yrkandet nu är komplett,
avsluta kompletteringen utan handläggaråtgärd. Eventet publiceras av
identitet-prenumeration-tjänsten till det `replyTo`-topic som angavs vid prenumerationsskapandet
(FRKOMP-FR-03.7). Eventet innehåller inget uppdaterat identitetsdata — ramverket hämtar
aktuell handläggning för att avgöra om kompletteringen är klar.

- **FRKOMP-FR-11.1** Ramverket ska ta emot `IdentitetUppdateradEvent` från konfigurerad
  Kafka-topic. `prenumerationId` i eventet används som `handlaggningId` för att hämta
  handläggning.
- **FRKOMP-FR-11.2** Vid mottaget event ska ramverket hämta aktuell handläggning och anropa
  `isKompletteringRequired()`.
- **FRKOMP-FR-11.3** Om `isKompletteringRequired()` returnerar false ska ramverket avsluta
  OUL-uppgiften, avregistrera prenumerationen, uppdatera handläggningen och skicka svar med
  `utfall = JA` på regelns konfigurerade svars-topic.
- **FRKOMP-FR-11.4** Om `isKompletteringRequired()` returnerar true (kompletteringen är
  fortfarande ofullständig) ska eventet ignoreras utan att något svar skickas. Kompletteringen
  fortsätter och ytterligare event kan komma.
- **FRKOMP-FR-11.5** Fel vid bearbetning av `IdentitetUppdateradEvent` ska loggas. Inget
  felsvar skickas på Kafka — eventuell återhämtning sker via handläggare som använder
  REST-flödet.
- **FRKOMP-FR-11.6** *(ej testbar — konfigurationskrav)* Ramverket ska prenumerera på
  `IdentitetUppdateradEvent` från den topic som konfigureras i property
  `identitetprenumeration.reply-to-topic` (samma property som FRKOMP-FR-10.5).
- **FRKOMP-FR-11.7** Fel vid läsning av korrelationsdata ska i likhet med FRKOMP-FR-11.5
  tyst loggas utan att något felsvar skickas på Kafka.

---

## 2. Icke-funktionella krav

### FRKOMP-NFR-01 — Tillförlitlighet

- **FRKOMP-NFR-01.1** Ramverket ska garantera att ett kompletteringssvar alltid skickas för
  varje mottagen kompletteringsförfrågan — antingen med `utfall = JA` eller med felinformation.
- **FRKOMP-NFR-01.2** Om komplettering initieras ska svaret skickas när kompletteringen är
  avslutad eller när timeout löpt ut — inte direkt vid mottagandet av förfrågan.
- **FRKOMP-NFR-01.3** Om en identitetsprenumeration är aktiv när kompletteringen avslutas via
  REST-flödet (FRKOMP-FR-04), ska prenumerationen avregistreras som del av samma flöde så att
  inga kvarvarande event kan trigga ett dubbelt svar.

### FRKOMP-NFR-02 — Observerbarhet

- **FRKOMP-NFR-02.1** Ramverket ska logga vilken av de två vägarna ("komplettering behövs
  inte" respektive "komplettering utförd av handläggare") som lett fram till ett givet svar,
  för att stödja felsökning och uppföljning.
