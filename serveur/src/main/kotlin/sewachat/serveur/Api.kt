package sewachat.serveur

import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.annotation.*
import java.util.Base64
import java.util.HexFormat

class Numero(val numero: String)
/** [jeton] : l'adresse de ce téléphone chez le service de notification, ou vide pour ne plus être réveillé. */
class JetonReveil(val jeton: String?)
class CodeRecu(val code: String)
class DemandeRelais(val destinataire: ByteArray, val nombre: Int)
class Complement(val enveloppes: List<EnveloppeRecue> = emptyList(), val nombre: Int = 0)
class Identite(val cle: String, val version: String)

@RestController
@RequestMapping("/v1")
class Api(
    private val reglages: Reglages,
    private val activation: Activation,
    private val famille: Famille,
    private val messages: Messages,
    private val signalements: Signalements,
) {
    @GetMapping("/serveur")
    fun serveur() = Identite(Base64.getEncoder().encodeToString(reglages.cles.publique), "2.0.0")

    @GetMapping("/moi")
    fun moi(@RequestAttribute moi: Moi) = signalements.etat(moi)

    @PostMapping("/activation")
    fun activer(@RequestAttribute moi: Moi, @RequestBody n: Numero) = activation.demander(moi, n.numero)

    @PostMapping("/activation/code")
    fun confirmer(@RequestAttribute moi: Moi, @RequestBody c: CodeRecu) = activation.confirmer(moi, c.code)

    @GetMapping("/famille")
    fun famille(@RequestAttribute moi: Moi) = famille.lire(moi)

    @PutMapping("/famille")
    fun declarer(@RequestAttribute moi: Moi, @RequestBody l: Liens) = famille.declarer(moi, l)

    @PutMapping("/cartes")
    fun cartes(@RequestAttribute moi: Moi, @RequestBody c: List<Carte>) = famille.cartes(moi, c)

    @PutMapping("/reveil")
    fun reveil(@RequestAttribute moi: Moi, @RequestBody j: JetonReveil) = famille.reveil(moi, j.jeton)

    @PostMapping("/relais")
    fun proposer(@RequestAttribute moi: Moi, @RequestBody d: DemandeRelais) = messages.proposer(moi, d.destinataire, d.nombre)

    @PostMapping("/messages")
    fun deposer(@RequestAttribute moi: Moi, @RequestBody m: NouveauMessage) = messages.deposer(moi, m)

    @PostMapping("/messages/{id}/complement")
    fun completer(@RequestAttribute moi: Moi, @PathVariable id: String, @RequestBody c: Complement) = messages.completer(moi, octets(id), c.enveloppes, c.nombre)

    @DeleteMapping("/messages/{id}")
    fun annuler(@RequestAttribute moi: Moi, @PathVariable id: String) = messages.annuler(moi, octets(id))

    @PostMapping("/recus")
    fun recus(@RequestAttribute moi: Moi, @RequestBody ids: List<ByteArray>) = messages.recus(moi, ids)

    @PostMapping("/taches")
    fun resultats(@RequestAttribute moi: Moi, @RequestBody r: List<Resultat>) = messages.resultats(moi, r)

    @GetMapping("/nouvelles")
    fun nouvelles(@RequestAttribute moi: Moi, @RequestParam(defaultValue = "0") depuis: Long, @RequestParam(defaultValue = "0") attendre: Int) =
        messages.nouvelles(moi, depuis, attendre)

    @PostMapping("/signalements")
    fun signaler(@RequestAttribute moi: Moi, @RequestBody s: NouveauSignalement) = signalements.signaler(moi, s)

    @PostMapping("/sanctions/{id}/contestation")
    fun contester(@RequestAttribute moi: Moi, @PathVariable id: Long, @RequestBody c: Contestation) = signalements.contester(moi, id, c)

    private fun octets(id: String): ByteArray = try {
        HexFormat.of().parseHex(id)
    } catch (e: IllegalArgumentException) {
        refuser("INCONNU", HttpStatus.NOT_FOUND)
    }
}

@RestControllerAdvice
class Erreurs {
    class Erreur(val erreur: String)

    @ExceptionHandler(Refus::class)
    fun refus(e: Refus) = ResponseEntity.status(e.statut).body(Erreur(e.raison))

    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun illisible(e: HttpMessageNotReadableException) = ResponseEntity.badRequest().body(Erreur("MESSAGE"))
}
