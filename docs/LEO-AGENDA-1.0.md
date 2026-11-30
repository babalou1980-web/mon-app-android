# Léo Agenda 1.0 — cahier des charges validé

## Interface BOOX Tab X
Disposition paysage inspirée de Calendar Memo : 37 % calendrier mensuel et événements à gauche, 63 % feuille manuscrite à droite. Noir et blanc, lignes espacées de 8 mm, pagination multipage. Sélection d’un événement : afficher ses notes à droite; retour aux notes du jour. Icône discrète pour les événements annotés.

## Pixel 10 Pro Fold
Vue mensuelle sombre inspirée de Google Agenda, couleurs et événements multijours conservés. Vue quotidienne : événements cliquables et heures en haut, feuille blanche lignée en bas, séparateur ajustable, plein écran. Fiche événement avec notes liées. Adapter aux écrans plié et déplié. Glissements horizontaux sur calendrier pour changer de date, sur feuille pour changer de page; pas de flèches. Sur BOOX, stylet réservé à l’écriture, gestes tactiles distincts.

## Modèle de notes
Notes du jour par date locale; notes d’événement par identifiant stable de calendrier et d’événement, occurrence distincte pour récurrences; pages et traits vectoriels avec pression. Index de dossier par numéro 500-01 normalisé, historique des audiences sans fusion de leurs notes. Déplacement du même événement : notes suivent. Si report avec création d’un nouvel événement, proposer lien explicite à l’ancien et historique du dossier; ne pas transférer silencieusement. Suppression : archiver les notes. Export PDF par page, journée, événement ou dossier.

## Écriture et validation
Évaluer SDK BOOX pour encre à faible latence; moteur Android de repli. Comparer physiquement à Calendar Memo : latence, pression, rejet de paume, gomme, précision, absence de traits perdus. Ne pas considérer la compilation comme validation. Tester pagination, gestes, rotation, pliage, redémarrage et export.

## Synchronisation
Google Agenda reste source des événements. Notes éditables hors ligne, synchronisation Drive chiffrée, identifiants stables, sauvegarde locale et résolution non destructive des conflits. Tester deux appareils, modifications concurrentes, reports, suppression, mode avion et reprise. Stabiliser signature APK et OAuth avant déploiement. Aucun dossier réel avant validation de sécurité et autorisation applicable. Vérifier séparément disponibilité des tâches Google dans les API utilisées.

## Ordre de réalisation
1. Maquettes et prototype d’écriture BOOX.
2. Interfaces adaptatives et navigation.
3. Notes par événement et index de dossier.
4. Synchronisation et signature stable.
5. Export et tests sur les deux appareils.

Statut : exigences validées; implémentation et tests non validés.
