package cz.insuit.eet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import javax.xml.XMLConstants;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

/** {@link EetClient#auditProblem} on the recorded playground exchange, and on answers signed by the test key. */
class AuditTest {

    private static final UUID ID = UUID.fromString("90a4595c-288d-401d-bc20-08c8bcf1ed96");
    private static final String TAX_OFFICE = "NTRCZ-72080043";

    @Test
    void aRecordedConfirmationHolds() throws Exception {
        assertEquals(Optional.empty(), EetClient.auditProblem(recorded(), Environment.PLAYGROUND));
    }

    @Test
    void aPlaygroundAnswerIsNoEvidenceInProduction() throws Exception {
        assertTrue(problem(recorded(), Environment.PRODUCTION).startsWith("test=true"));
    }

    @Test
    void anAnswerToAnotherMessageIsRefused() throws Exception {
        Result.Exchange e = recorded();
        Result.Exchange other = new Result.Exchange(UUID.randomUUID(), e.request(), e.response(), null);
        assertTrue(problem(other, Environment.PLAYGROUND).contains("answers message"));
    }

    @Test
    void nothingStoredOrNothingReadableIsRefused() throws Exception {
        Result.Exchange e = recorded();
        assertEquals(
                "no response was stored",
                problem(new Result.Exchange(ID, e.request(), null, null), Environment.PLAYGROUND));
        assertTrue(problem(new Result.Exchange(ID, e.request(), "<html/>", null), Environment.PLAYGROUND)
                .contains("no SOAP Body"));
    }

    @Test
    void anErrorAnswerIsNotAConfirmation() throws Exception {
        String error = new String(SoapTest.recorded("verified-response.xml"), StandardCharsets.UTF_8);
        assertTrue(problem(new Result.Exchange(ID, recorded().request(), error, null), Environment.PLAYGROUND)
                .startsWith("the response is not a confirmation"));
    }

    @Test
    void aChangedConfirmationIsRefused() throws Exception {
        Result.Exchange e = recorded();
        String changed = stored(e).replace("-986a62bcf140-ff", "-986a62bcf141-ff");
        assertEquals(
                "the signature does not match the Body",
                problem(new Result.Exchange(ID, e.request(), changed, null), Environment.PLAYGROUND));
    }

    @Test
    void aChangedRequestIsRefused() throws Exception {
        Result.Exchange e = recorded();
        String changed = e.request().replace("celk_trzba=\"123.50\"", "celk_trzba=\"923.50\"");
        assertTrue(!changed.equals(e.request()), "the fixture's amount moved");
        assertEquals(
                "the stored request is not a signed message: the signature does not match the Body",
                problem(new Result.Exchange(ID, changed, e.response(), null), Environment.PLAYGROUND));
    }

    @Test
    void aRequestOfAnotherMessageIsRefused() throws Exception {
        String other = new String(
                Soap.request(Submission.of(SoapTest.sale()), OffsetDateTime.now(ZoneOffset.UTC), TestKeys.signer()),
                StandardCharsets.UTF_8);
        String problem = problem(new Result.Exchange(ID, other, recorded().response(), null), Environment.PLAYGROUND);
        assertTrue(problem.startsWith("the stored request is message "), problem);
    }

    @Test
    void aConfirmationFromSomebodyElseIsRefused() throws Exception {
        String problem = present(EetClient.auditProblem(
                recorded(),
                Environment.PLAYGROUND,
                Collections.emptyList(),
                Collections.emptyList(),
                "NTRCZ-00000000"));
        assertTrue(problem.contains("does not chain"), problem);
    }

    /** The key's certificate is valid from now on: what tells "at the answer" from "now" is a time before that. */
    @Test
    void theCertificateIsJudgedAtTheTimeOfTheAnswer() throws Exception {
        assertNull(signed(OffsetDateTime.now(ZoneOffset.UTC).plusDays(1).toString()));
        String before = present(signed("2020-01-01T00:00:00+01:00"));
        assertTrue(before.startsWith("the signing certificate was not valid at"), before);
    }

    @Test
    void anAnswerWithoutAUsableTimeIsRefusedAndStillRead() throws Exception {
        assertEquals("the response has no valid dat_prij to check the certificate at", present(signed("yesterday")));
        assertEquals(null, Soap.parse(signedResponse("yesterday").getBytes(StandardCharsets.UTF_8)).receivedAt);
    }

    @Test
    void aTimeOutsideTheCertificatesValidityOrOutOfRangeIsRefused() throws Exception {
        assertTrue(present(signed("2040-01-01T00:00:00+01:00")).startsWith("the signing certificate was not valid at"));
        assertTrue(present(signed("+999999999-12-31T00:00:00Z")).startsWith("dat_prij is out of range"));
    }

    @Test
    void anAnswerWithoutADatePrijOrAMessageIdIsRefused() throws Exception {
        assertTrue(present(signed(null)).startsWith("the response has no valid dat_prij"));
        String problem = present(
                signedWith(OffsetDateTime.now(ZoneOffset.UTC).plusDays(1).toString(), TAX_OFFICE, false));
        assertTrue(problem.startsWith("the response answers message null"), problem);
    }

    @Test
    void aConfirmationSignedForAnotherOrganisationIsRefused() throws Exception {
        String problem = present(
                signedWith(OffsetDateTime.now(ZoneOffset.UTC).plusDays(1).toString(), "NTRCZ-00000000", true));
        assertTrue(problem.startsWith("the signing certificate belongs to " + TAX_OFFICE), problem);
    }

    @Test
    void aRequestThatIsNotXmlIsRefused() throws Exception {
        String problem = problem(new Result.Exchange(ID, "<x", recorded().response(), null), Environment.PLAYGROUND);
        assertTrue(problem.startsWith("the stored request is not a signed message"), problem);
    }

    private static @Nullable String signed(@Nullable String datPrij) throws Exception {
        return signedWith(datPrij, TAX_OFFICE, true);
    }

    private static @Nullable String signedWith(@Nullable String datPrij, String organization, boolean withId)
            throws Exception {
        Signer key = TestKeys.signer();
        Submission submission = Submission.of(SoapTest.sale());
        String request =
                new String(Soap.request(submission, OffsetDateTime.now(ZoneOffset.UTC), key), StandardCharsets.UTF_8);
        String response = signedResponse(withId ? submission.messageId() : null, datPrij, key);
        return EetClient.auditProblem(
                new Result.Exchange(submission.messageId(), request, response, null),
                Environment.PRODUCTION,
                Collections.singletonList(key.certificate()),
                Collections.emptyList(),
                organization);
    }

    private static String signedResponse(String datPrij) throws Exception {
        return signedResponse(UUID.randomUUID(), datPrij, TestKeys.signer());
    }

    private static String signedResponse(@Nullable UUID id, @Nullable String datPrij, Signer key) {
        Document doc = Soap.newDocument();
        Element envelope = doc.createElementNS(Soap.SOAP_NS, "soapenv:Envelope");
        // Declared as attributes, which is all the canonicalisation reads, as Soap.request does for its own prefixes.
        envelope.setAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, "xmlns:soapenv", Soap.SOAP_NS);
        envelope.setAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI, "xmlns:eet", Soap.EET_NS);
        doc.appendChild(envelope);
        Element header = doc.createElementNS(Soap.SOAP_NS, "soapenv:Header");
        envelope.appendChild(header);
        Element body = doc.createElementNS(Soap.SOAP_NS, "soapenv:Body");
        envelope.appendChild(body);
        Element odpoved = doc.createElementNS(Soap.EET_NS, "eet:Odpoved");
        body.appendChild(odpoved);
        Element hlavicka = doc.createElementNS(Soap.EET_NS, "eet:Hlavicka");
        if (id != null) hlavicka.setAttribute("uuid_zpravy", id.toString());
        if (datPrij != null) hlavicka.setAttribute("dat_prij", datPrij);
        odpoved.appendChild(hlavicka);
        Element potvrzeni = doc.createElementNS(Soap.EET_NS, "eet:Potvrzeni");
        potvrzeni.setAttribute("pok", "62ebb536-7dec-47a9-8786-986a62bcf140");
        odpoved.appendChild(potvrzeni);
        Soap.sign(header, body, key);
        return new String(Soap.serialize(doc), StandardCharsets.UTF_8);
    }

    private static String stored(Result.Exchange e) {
        return Objects.requireNonNull(e.response());
    }

    private static Result.Exchange recorded() throws Exception {
        return new Result.Exchange(
                ID,
                new String(SoapTest.recorded("accepted-request.xml"), StandardCharsets.UTF_8),
                new String(SoapTest.recorded("accepted-response.xml"), StandardCharsets.UTF_8),
                null);
    }

    private static String problem(Result.Exchange exchange, Environment environment) {
        return EetClient.auditProblem(exchange, environment)
                .orElseThrow(() -> new AssertionError("expected a problem"));
    }

    private static String present(@Nullable String problem) {
        return Objects.requireNonNull(problem, "expected a problem");
    }
}
