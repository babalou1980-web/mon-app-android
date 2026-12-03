# Liaison locale avec Léo Centre de contrôle (branche d’essai)

Cette branche est une préparation technique, pas une mise à jour distribuée. Elle ne modifie pas
Drive, OAuth, les notes, l’écriture de calendrier ni la branche BOOX.

Sur la version Pixel, ouvrir le bouton de réglages (roue dentée) dans Agenda papier et
sélectionner **Relier au Centre de contrôle**. L’option est éteinte par défaut. Autoriser
n’expose que le nombre d’occurrences d’aujourd’hui des calendriers affichés et autorisés au
moment de la confirmation. Masquer un calendrier l’exclut; un nouveau calendrier n’est pas
ajouté automatiquement. Désactiver dans le même panneau retire l’autorisation.

Protocole (lecture seule) : `content://<applicationId>.leocentre`, `summary_v1`, sans
argument ni extra. Le résultat porte `status=ok|disabled|unavailable` et, seulement si
`ok`, un entier `today_events`. Le fournisseur exige le package et le certificat de production
du Centre, refuse un UID partagé, vérifie les autorisations locales et ne répond pas avec
un nombre lorsque l’appareil est verrouillé. Android conserve ses autorisations usuelles.
Le nombre distingue les événements à l’heure locale et les journées entières à date UTC;
une occurrence identique n’est comptée qu’une fois. Aucun titre, lieu, compte, horaire,
dossier, identifiant de calendrier ou note n’est partagé. Aucune persistance des valeurs,
aucun nouvel accès réseau et aucun changement de configuration Google.

Validation JVM : durée du jour local autour du changement d’heure, chevauchements
et bornes de minuit, journée entière UTC, exclusion des intervalles invalides, déduplication.
Le fournisseur Kotlin compile avec les API Android. À vérifier sur un appareil : absence
de partage à l’installation, affichage du nombre après autorisation, sélection restreinte,
révocation, écran verrouillé et refus d’un appelant non autorisé.

## Blocage de distribution

La compilation verte no 61 (Pixel 0.13) a un certificat d’APK différent de celui signalé
par la restauration de la clé dans la compilation no 62. Cette dernière a échoué avant
compilation et bloque à juste titre une signature inattendue. Ne lancer aucune installation
ni modifier le projet OAuth pour contourner le problème. Reprendre en confirmant l’édition,
le package et le certificat de l’APK réellement installé puis en établissant la disponibilité
de la clé correspondante dans un environnement de signature protégé. Ne livrer que si
les certificats de la version installée et de la mise à jour concordent exactement.
