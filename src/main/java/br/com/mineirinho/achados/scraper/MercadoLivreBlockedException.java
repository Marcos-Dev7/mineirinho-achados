package br.com.mineirinho.achados.scraper;

public class MercadoLivreBlockedException extends MercadoLivreScraperException {

    public MercadoLivreBlockedException(String message) {
        super(message);
    }

    public MercadoLivreBlockedException(String message, Throwable cause) {
        super(message, cause);
    }
}
