package br.com.mineirinho.achados.scraper;

public class MercadoLivreScraperException extends RuntimeException {

    public MercadoLivreScraperException(String message) {
        super(message);
    }

    public MercadoLivreScraperException(String message, Throwable cause) {
        super(message, cause);
    }
}
