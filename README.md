# SewaSmS

SewaSmS est une messagerie Android qui échange des textes, des photos et des messages vocaux par SMS, sans Internet.

- Tous les SMS du téléphone s'affichent dans SewaSmS, qui peut devenir son application SMS par défaut. Les MMS ne sont pas pris en charge.
- Une photo part en aperçu de 8 SMS environ. Le destinataire peut ensuite demander la version nette.
- Un message vocal de 10 secondes part en 14 SMS environ. Il dure une minute au plus, et vous pouvez l'écouter avant de l'envoyer.
- Les messages sont chiffrés entre deux téléphones qui ont SewaSmS. Sans SewaSmS en face, les textes partent en SMS ordinaires. Un code de 24 chiffres, à comparer de vive voix, garantit l'identité du contact.
- Des SMS perdus en route ne bloquent ni une photo ni une voix : quelques SMS de secours les reconstituent.
- Le nombre de SMS est affiché avant chaque envoi.
- Les paramètres contiennent une mesure des performances du téléphone et de la liaison SMS avec un contact.

## Installer

Google Play Protect bloque l'installation directe des applications qui lisent les SMS. L'installation se fait donc par câble, depuis un ordinateur Windows :

1. Sur le téléphone : Paramètres, « À propos du téléphone », touchez sept fois « Numéro de build ». Puis, dans « Options pour les développeurs », activez « Débogage USB ».
2. Branchez le téléphone à l'ordinateur et acceptez le message affiché sur le téléphone.
3. Téléchargez [installer.bat](../../releases/latest/download/installer.bat), puis double-cliquez dessus. Il télécharge la dernière version et l'installe sur chaque téléphone branché. Il a besoin de l'outil « adb » de Google, fourni avec Android Studio ou les [platform-tools](https://developer.android.com/tools/releases/platform-tools).
4. Débranchez le téléphone et désactivez « Débogage USB ».

Touchez ensuite « Nouveau message », choisissez un contact et écrivez.

- **Votre contact a SewaSmS** : les deux téléphones se relient seuls au premier message, qui coûte 1 SMS de plus. La suite est chiffrée.
- **Il ne l'a pas, ou n'a plus de SMS pour répondre** : rien n'est bloqué. Vos textes partent en SMS ordinaires, non chiffrés. Vos photos et vos messages vocaux partent aussi, mais ils ne s'ouvrent que dans SewaSmS. Ailleurs, ils s'affichent comme des SMS illisibles.
- **Le bouton de droite est un micro** tant que rien n'est écrit. Touchez-le pour enregistrer, ou gardez-le enfoncé et relâchez pour envoyer. Glissez vers la gauche pour annuler.
- **Un appui long** sur un message permet de le copier, de le modifier, de le renvoyer ou de le supprimer. Un appui long sur une conversation permet de la supprimer.

Les SMS sont ceux de votre forfait et sont facturés par votre opérateur.

## Organisation du code

| Module | Rôle |
|---|---|
| `protocole` | Découpage, correction des pertes, chiffrement, reprise. Kotlin pur, sans Android. |
| `codec` | Compression des photos en AV1, avec libaom, et de la voix avec les réseaux de neurones d'Opus (DRED et FARGAN). |
| `transport` | Envoi et réception des SMS. |
| `app` | Écrans, base de données et fonctionnement en arrière-plan. |

L'APK est compilé et vérifié par GitHub Actions à chaque envoi de code. Une étiquette `v*` publie une version.

## Licences des composants

Voir [LICENCES.txt](app/src/main/assets/LICENCES.txt), aussi inclus dans l'APK.
