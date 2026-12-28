package com.mateus.obdmeriva.ui

/**
 * Montagem das URIs de intent para o Google Maps (v0.3).
 *
 * Sem chave de API e sem custo: só intents oficiais de visualização.
 * - Navegação: `google.navigation:q=<destino>` (pacote do Maps na Activity).
 * - Direções na web (fallback sem o Maps): `https://www.google.com/maps/dir/?api=1&destination=`
 * - Busca: `https://www.google.com/maps/search/?api=1&query=` e, como
 *   último recurso, `geo:0,0?q=` (qualquer app de mapa).
 *
 * Limite honesto: nenhum desses intents permite pré-selecionar a rota
 * econômica (nem qualquer alternativa); a escolha é feita dentro do
 * Google Maps. Lógica pura (sem Android) para ser testável em JVM.
 */
object MapsLinks {
    const val PACOTE_MAPS = "com.google.android.apps.maps"
    const val PACOTE_WAZE = "com.waze"

    /** Destino normalizado (sem espaços nas pontas) ou null se vazio. */
    fun normalizar(destino: String?): String? =
        destino?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * Percent-encoding UTF-8 (RFC 3986): mantém só os não reservados
     * [A-Za-z0-9-_.~]; espaço vira %20 (não '+'), acentos e caracteres
     * especiais viram %XX por byte UTF-8.
     */
    fun codificar(texto: String): String {
        val sb = StringBuilder()
        for (b in texto.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xFF
            val ch = c.toChar()
            if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' ||
                ch == '-' || ch == '_' || ch == '.' || ch == '~'
            ) {
                sb.append(ch)
            } else {
                sb.append('%').append(String.format("%02X", c))
            }
        }
        return sb.toString()
    }

    /** Navegação turno a turno no Google Maps; null se destino vazio. */
    fun uriNavegacao(destino: String?): String? =
        normalizar(destino)?.let { "google.navigation:q=${codificar(it)}" }

    /** Direções via URL oficial (fallback se o Maps não estiver instalado). */
    fun uriDirecoesWeb(destino: String?): String? =
        normalizar(destino)?.let {
            "https://www.google.com/maps/dir/?api=1&destination=${codificar(it)}"
        }

    /** Busca do local no Google Maps, sem iniciar navegação. */
    fun uriBuscaMaps(destino: String?): String? =
        normalizar(destino)?.let {
            "https://www.google.com/maps/search/?api=1&query=${codificar(it)}"
        }

    /** Navegação no Waze (deep link oficial); null se destino vazio. */
    fun uriWaze(destino: String?, navegar: Boolean): String? =
        normalizar(destino)?.let {
            "https://waze.com/ul?q=${codificar(it)}" + if (navegar) "&navigate=yes" else ""
        }

    /** Busca genérica geo: (qualquer app de mapa); último fallback. */
    fun uriGeoBusca(destino: String?): String? =
        normalizar(destino)?.let { "geo:0,0?q=${codificar(it)}" }
}
