# Léo Agenda · essai — aperçu du calendrier Android

Petit pont local, réversible et installé à côté d’Agenda papier. Il ne lit ni ne migre le
carnet manuscrit. L’app originale, le BOOX et la synchronisation restent inchangés.

## Consentement et limites
1. Ouvrir **Léo Agenda · essai → Choisir les calendriers**. Le système explique son
   autorisation de lecture au niveau du profil Android; elle n’est pas demandée au démarrage.
2. Cocher les calendriers affichés par Android, puis **Partager le nombre seulement**.
   La liste des choix n’est pas précochée la première fois. Le sélecteur montre uniquement
   des noms d’affichage locaux; aucun nom de compte n’est lu.
3. Le Centre reçoit le nombre d’événements d’aujourd’hui des calendriers choisis, jamais
   leurs titres, lieux, horaires, identifiants ou notes. Les événements invisibles dans
   Android, non synchronisés sur l’appareil ou d’un autre profil ne sont pas reproduits ici.
4. **Désactiver le partage** supprime la sélection. On peut aussi retirer la permission
   dans Android ou désinstaller cet aperçu sans toucher à l’ancien Agenda.

Le pont ne demande ni réseau, ni accès en écriture, ni Drive. Les seules données persistées
sont les identifiants des calendriers choisis dans les réglages privés de ce pont. Les valeurs
lues sont comptées à la demande, soumises à un contrôle de date/fraîcheur et non conservées.

## Interface et compilation
Package `ca.leo.agenda.essai` ; activité `com.example.monapp.MainActivity`.
`content://ca.leo.agenda.essai.leocentre`, méthode `summary_v1`, argument nul, extras
nuls ou vides. `status=ok|disabled|unavailable`. Avec `ok` seulement : entier
`today_events`, chaîne ISO `day` (date de l’appareil), long `captured_at_ms` (epoch ms).
Le fournisseur refuse les autres appelants, impose le package, l’UID exclusif et le
certificat du Centre, et ne donne aucune valeur si le téléphone est verrouillé. Samsung/
Google Agenda ne sont pas appelés par intent et aucun gestionnaire d’événements n’est requis.

Compiler avec JDK 17, Gradle et SDK Android 35. `testDebugUnitTest` vérifie des données
synthétiques; `scripts/build-preview.sh` utilise les fichiers hors Git indiqués par
`LEO_AGENDA_KEYSTORE` et `LEO_AGENDA_PASS_FILE`, puis vérifie l’APK. SHA-256 public de
signature 0.1.0 : `f4989771a87b4fa179066abc98d4ba81e30b980239e69e10f460242b74591898`.
Conserver cette clé de distribution protégée pour les mises à jour de ce pont seulement.

## Reprise d’un vrai transfert de notes : inspection du source historique
- `MainActivity.kt` conserve les pages JSON dans `filesDir/leo_agenda_notes`, y compris
  les pages suffixées et les cahiers par événement. C’est l’espace privé de l’application,
  inaccessible au nouveau package. Le manifeste historique n’exporte pas de fournisseur
  de notes et désactive Android Backup.
- `CryptoNoteManager.kt` met les révisions locales dans `filesDir/leo_agenda_backups`,
  accessibles par **Restaurer une version précédente** dans l’app d’origine, sans export
  de sauvegarde structurée ni accès à partir d’un nouveau package.
- `NotebookPdf.kt` et `ActivityResultContracts.CreateDocument("application/pdf")` fournissent
  un export manuel de pages PDF lisibles. Il ne préserve pas les traits vectoriels
  rééditables, l’historique de fusion ou les associations d’événement comme un transfert
  de cahier. Aucun import structuré SAF, archive migratoire ou `OpenDocument` n’a été
  constaté dans la version 0.13.
- `DriveSyncManager.kt` utilise le scope OAuth `drive.file`, les métadonnées du coffre,
  les pages chiffrées et les répliques. Le mécanisme est bidirectionnel avec écriture
  possible, exige la phrase secrète et les accès OAuth existants; la synchronisation
  n’est pas un export. Ne pas présumer qu’une nouvelle identité Android pourrait réutiliser
  le coffre, l’identifiant d’authentification, les droits aux fichiers ou les notes
  non encore synchronisées.
- Route privilégiée : retrouver la signature adaptée à l’app installée, publier une
  extension locale avec consentement, conserver le même package et éviter toute
  migration. À défaut, conserver l’app d’origine. Un transfert éditable demanderait
  un export/import structuré authentifié à partir d’une version compatible, ou un
  projet distinct et autorisé de récupération Drive en lecture seule. Valider avec
  données synthétiques (complétude, conflit sans écrasement, retour arrière) avant tout
  usage réel. Aucune de ces opérations n’est exécutée par cet aperçu.

## Aperçu 0.1.1 : distinguer lecture et raccordement

Après installation par-dessus 0.1.0, ouvrir **Léo Agenda · essai**. L’écran montre le
compteur local du jour pour les calendriers explicitement choisis; **Revérifier le
compteur** relit à la demande. Un zéro confirmé et une lecture indisponible ont des
messages distincts. Si ce compteur est positif mais que le Centre n’affiche rien après
**Aujourd’hui → Actualiser**, le problème se situe après la lecture du calendrier.
Aucun changement à `summary_v1`, à la signature ou aux autorisations. Les événements
instantanés à minuit local appartiennent bien au jour qui commence.

## Aperçu 0.2.0 : titres et heures sur demande

L’option **Autoriser les titres et heures** s’active séparément, après confirmation.
Elle est désactivée par défaut et révoquée quand la sélection de calendriers est
confirmée de nouveau, le partage est désactivé ou l’accès Android retiré (détails
immédiatement indisponibles sans cette permission). Le compteur reste inchangé.

Le fournisseur authentifié accepte aussi `details_v1`, sans argument ni extras.
Après consentement et téléphone déverrouillé, une réponse `ok` comporte `day`,
`captured_at_ms`, et deux listes alignées `titles` et `times` d’au plus 32 entrées
du jour. Les titres sont limités, non conservés; aucun lieu, compte ou note n’est lu.
Les entrées journée entière précèdent les autres, puis les heures sont locales.
`disabled` et `unavailable` ne comportent aucune donnée. Le Centre doit protéger
ces détails derrière son propre déverrouillage et les effacer dès qu’il est masqué.
