package se.fk.rimfrost.framework.regel.komplettering;

import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import se.fk.rimfrost.framework.handlaggning.adapter.HandlaggningAdapter;
import se.fk.rimfrost.framework.handlaggning.model.Handlaggning;
import se.fk.rimfrost.framework.handlaggning.model.HandlaggningUpdate;
import se.fk.rimfrost.framework.handlaggning.model.Yrkande;
import se.fk.rimfrost.framework.regel.RegelKafkaConnector;
import se.fk.rimfrost.framework.regel.RegelTestData;
import se.fk.rimfrost.framework.regel.Utfall;
import se.fk.rimfrost.framework.regel.error.RegelFelkod;
import se.fk.rimfrost.framework.regel.komplettering.logic.RegelKompletteringRequestHandler;
import se.fk.rimfrost.framework.regel.komplettering.logic.RegelKompletteringService;
import se.fk.rimfrost.framework.identitetprenumeration.exception.IdentitetPrenumerationException;
import se.fk.rimfrost.framework.handlaggning.model.ImmutableIdtyp;
import se.fk.rimfrost.framework.regel.komplettering.logic.exception.CorrelationDataReadException;
import se.fk.rimfrost.framework.regel.komplettering.logic.exception.EndOulUppgiftException;
import se.fk.rimfrost.framework.regel.komplettering.logic.exception.KompletteringIncompleteException;
import se.fk.rimfrost.framework.regel.oul.logic.entity.OulUppgiftSpec;
import se.fk.rimfrost.framework.regel.oul.logic.exception.OulServiceException;
import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@QuarkusTest
class RegelKompletteringRequestHandlerTest extends AbstractRegelKompletteringTestBase
{
   @InjectMock
   HandlaggningAdapter handlaggningAdapter;

   @InjectMock
   RegelKompletteringService<?> regelKompletteringService;

   @Inject
   RegelKompletteringRequestHandler regelKompletteringRequestHandler;

   private Handlaggning createHandlaggning()
   {
      var yrkande = Mockito.mock(Yrkande.class);
      var handlaggning = Mockito.mock(Handlaggning.class);

      Mockito.when(yrkande.ingangtypId()).thenReturn("b1cb6133-11af-4a30-9180-5ea8104a74c7");
      Mockito.when(handlaggning.yrkande()).thenReturn(yrkande);
      Mockito.when(handlaggning.id()).thenReturn(UUID.randomUUID());
      Mockito.when(handlaggning.handlaggningIdTyp()).thenReturn(UUID.randomUUID().toString());
      Mockito.when(handlaggning.handlaggningIdVarde()).thenReturn(UUID.randomUUID().toString());
      Mockito.when(handlaggning.version()).thenReturn(1);
      Mockito.when(handlaggning.skapadTS()).thenReturn(OffsetDateTime.now());
      Mockito.when(handlaggning.avslutadTS()).thenReturn(OffsetDateTime.now());
      Mockito.when(handlaggning.handlaggningspecifikationId()).thenReturn(UUID.randomUUID());

      return handlaggning;
   }

   @Test
   @DisplayName("FRKOMP-FR-03.1, FRKOMP-FR-03.2: Kafka response with Utfall=JA is sent directly if komplettering not required")
   void should_not_create_oul_task_if_komplettering_not_required() throws Exception
   {
      var handlaggningId = UUID.randomUUID();
      var handlaggning = createHandlaggning();

      Mockito.when(handlaggningAdapter.readHandlaggning(DEFAULT_HANDLAGGNING_INSTANCE_BASE_URL, handlaggningId))
            .thenReturn(handlaggning);
      Mockito.when(regelKompletteringService.isKompletteringRequired(Mockito.any())).thenReturn(false);

      regelKafkaConnector.sendRegelRequest(DEFAULT_HANDLAGGNING_INSTANCE_BASE_URL, handlaggningId.toString());
      var response = regelKafkaConnector.waitForRegelResponse();

      assertEquals(Utfall.JA, response.getData().getUtfall());
      verify(handlaggningAdapter).readHandlaggning(DEFAULT_HANDLAGGNING_INSTANCE_BASE_URL, handlaggningId);
      verify(regelKompletteringService).isKompletteringRequired(Mockito.any());
      verifyNoInteractions(oulUppgiftService);
   }

   @Test
   @DisplayName("FRKOMP-FR-03.1, FRKOMP-FR-03.3: OUL uppgift is created if komplettering is required")
   void should_create_oul_task_if_komplettering_required() throws Exception
   {
      var handlaggningId = UUID.randomUUID();
      var handlaggning = createHandlaggning();

      Mockito.when(handlaggningAdapter.readHandlaggning(DEFAULT_HANDLAGGNING_INSTANCE_BASE_URL, handlaggningId))
            .thenReturn(handlaggning);
      Mockito.when(regelKompletteringService.isKompletteringRequired(Mockito.any())).thenReturn(true);

      var captor = ArgumentCaptor.forClass(OulUppgiftSpec.class);
      Mockito.doNothing().when(oulUppgiftService).createOulUppgift(captor.capture());

      regelKafkaConnector.sendRegelRequest(DEFAULT_HANDLAGGNING_INSTANCE_BASE_URL, handlaggningId.toString());

      verify(handlaggningAdapter, timeout(5000)).readHandlaggning(DEFAULT_HANDLAGGNING_INSTANCE_BASE_URL, handlaggningId);
      verify(regelKompletteringService, timeout(5000)).isKompletteringRequired(Mockito.any());
      verify(oulUppgiftService, timeout(5000)).createOulUppgift(Mockito.any());
      var oulUppgiftSpec = captor.getValue();

      assertEquals(handlaggningId, oulUppgiftSpec.handlaggningId());
      assertNotNull(oulUppgiftSpec.aktivitetId());
      assertNotNull(oulUppgiftSpec.handlaggning());
      assertNotNull(oulUppgiftSpec.cloudEventData());
      assertNotNull(oulUppgiftSpec.cloudEventAttributes());
      assertEquals("TestUppgiftNamn", oulUppgiftSpec.regel());
      assertEquals("TestUppgiftBeskrivning", oulUppgiftSpec.beskrivning());
      assertEquals("C", oulUppgiftSpec.verksamhetslogik());
      assertEquals("ANSVARIG_HANDLAGGARE", oulUppgiftSpec.roll());
      assertEquals("/regel/komplettering", oulUppgiftSpec.url());
      assertNotNull(oulUppgiftSpec.erbjudande());
      assertEquals(UUID.fromString("a42ffaed-2f20-47e8-8499-f2f79ae2f45f"), oulUppgiftSpec.uppgiftSpecifikationId());
      assertEquals(1, oulUppgiftSpec.uppgiftSpecifikationVersion());
   }

   @Test
   @DisplayName("FRKOMP-FR-03.9, FRKOMP-FR-09.1: OUL uppgift is created with aktivitetId, processvyUrl and handlaggning instance base url from the regel request")
   void should_include_aktivitet_id_processvy_url_and_handlaggning_base_url_in_oul_spec() throws Exception
   {
      var handlaggningId = UUID.randomUUID();
      var handlaggning = createHandlaggning();
      var handlaggningInstanceBaseUrl = "http://handlaggning.url";

      Mockito.when(handlaggningAdapter.readHandlaggning(handlaggningInstanceBaseUrl, handlaggningId)).thenReturn(handlaggning);
      Mockito.when(regelKompletteringService.isKompletteringRequired(Mockito.any())).thenReturn(true);

      var payload = RegelTestData.newRegelRequestMessagePayload(handlaggningId.toString());
      payload.getData().setProcessvyUrl("/process/vah");
      payload.getData().setHandlaggningInstanceBaseUrl(handlaggningInstanceBaseUrl);
      inMemoryConnector.source(RegelKafkaConnector.regelRequestsChannel).send(payload);

      var captor = ArgumentCaptor.forClass(OulUppgiftSpec.class);
      verify(oulUppgiftService, timeout(5000)).createOulUppgift(captor.capture());
      var oulUppgiftSpec = captor.getValue();

      assertEquals(UUID.fromString(payload.getData().getAktivitetId()), oulUppgiftSpec.aktivitetId());
      assertEquals("/process/vah", oulUppgiftSpec.processvyUrl());
      assertEquals(handlaggningInstanceBaseUrl, oulUppgiftSpec.handlaggningInstanceBaseUrl());
   }

   @Test
   @DisplayName("FRKOMP-FR-07.2: OUL uppgift is created without processvyUrl when the regel request lacks it")
   void should_create_oul_uppgift_without_processvy_url() throws Exception
   {
      var handlaggningId = UUID.randomUUID();
      var handlaggning = createHandlaggning();

      Mockito.when(handlaggningAdapter.readHandlaggning(DEFAULT_HANDLAGGNING_INSTANCE_BASE_URL, handlaggningId))
            .thenReturn(handlaggning);
      Mockito.when(regelKompletteringService.isKompletteringRequired(Mockito.any())).thenReturn(true);

      regelKafkaConnector.sendRegelRequest(DEFAULT_HANDLAGGNING_INSTANCE_BASE_URL, handlaggningId.toString());

      var captor = ArgumentCaptor.forClass(OulUppgiftSpec.class);
      verify(oulUppgiftService, timeout(5000)).createOulUppgift(captor.capture());
      var oulUppgiftSpec = captor.getValue();

      assertNotNull(oulUppgiftSpec.aktivitetId());
      assertNull(oulUppgiftSpec.processvyUrl());
   }

   @Test
   @DisplayName("FRKOMP-FR-03.5: Kafka error is sent with error code RIMFROST_OTHER on runtime exception during handlaggning read")
   void should_send_error_response_on_handlaggning_read_failure_at_regel_request() throws Exception
   {
      var handlaggningId = UUID.randomUUID();

      Mockito.when(handlaggningAdapter.readHandlaggning(DEFAULT_HANDLAGGNING_INSTANCE_BASE_URL, handlaggningId))
            .thenThrow(new RuntimeException());

      regelKafkaConnector.sendRegelRequest(DEFAULT_HANDLAGGNING_INSTANCE_BASE_URL, handlaggningId.toString());
      var response = regelKafkaConnector.waitForRegelResponse();

      assertEquals(Utfall.ERROR, response.getData().getUtfall());
      assertEquals(RegelFelkod.RIMFROST_OTHER, response.getData().getError().getFelkod());
      verify(handlaggningAdapter).readHandlaggning(DEFAULT_HANDLAGGNING_INSTANCE_BASE_URL, handlaggningId);
      verifyNoInteractions(regelKompletteringService);
      verifyNoInteractions(oulUppgiftService);
   }

   @Test
   @DisplayName("FRKOMP-FR-03.6: Kafka error is sent with error code RIMFROST_OTHER on exception during komplettering service check")
   void should_send_error_response_on_komplettering_service_exception_at_regel_request() throws Exception
   {
      var handlaggningId = UUID.randomUUID();
      var handlaggning = createHandlaggning();

      Mockito.when(handlaggningAdapter.readHandlaggning(DEFAULT_HANDLAGGNING_INSTANCE_BASE_URL, handlaggningId))
            .thenReturn(handlaggning);
      Mockito.when(regelKompletteringService.isKompletteringRequired(Mockito.any())).thenThrow(new RuntimeException());

      regelKafkaConnector.sendRegelRequest(DEFAULT_HANDLAGGNING_INSTANCE_BASE_URL, handlaggningId.toString());
      var response = regelKafkaConnector.waitForRegelResponse();

      assertEquals(Utfall.ERROR, response.getData().getUtfall());
      assertEquals(RegelFelkod.RIMFROST_OTHER, response.getData().getError().getFelkod());
      verify(handlaggningAdapter).readHandlaggning(DEFAULT_HANDLAGGNING_INSTANCE_BASE_URL, handlaggningId);
      verify(regelKompletteringService).isKompletteringRequired(Mockito.any());
      verifyNoInteractions(oulUppgiftService);
   }

   @Test
   @DisplayName("FRKOMP-FR-03.4: Kafka error is sent with error code RIMFROST_OTHER on OUL exception")
   void should_send_error_response_on_oul_uppgift_service_exception_at_regel_request() throws Exception
   {
      var handlaggningId = UUID.randomUUID();
      var handlaggning = createHandlaggning();

      Mockito.when(handlaggningAdapter.readHandlaggning(DEFAULT_HANDLAGGNING_INSTANCE_BASE_URL, handlaggningId))
            .thenReturn(handlaggning);
      Mockito.when(regelKompletteringService.isKompletteringRequired(Mockito.any())).thenReturn(true);
      Mockito.doThrow(new RuntimeException()).when(oulUppgiftService).createOulUppgift(Mockito.any());

      regelKafkaConnector.sendRegelRequest(DEFAULT_HANDLAGGNING_INSTANCE_BASE_URL, handlaggningId.toString());
      var response = regelKafkaConnector.waitForRegelResponse();

      assertEquals(Utfall.ERROR, response.getData().getUtfall());
      assertEquals(RegelFelkod.RIMFROST_OTHER, response.getData().getError().getFelkod());
      verify(handlaggningAdapter).readHandlaggning(DEFAULT_HANDLAGGNING_INSTANCE_BASE_URL, handlaggningId);
      verify(regelKompletteringService).isKompletteringRequired(Mockito.any());
   }

   @Test
   @DisplayName("FRKOMP-FR-03.7: createPrenumeration is called when getPrenumerationsIdentiteter returns non-empty list")
   void should_register_prenumeration_when_identiteter_non_empty() throws Exception
   {
      var handlaggningId = UUID.randomUUID();
      var handlaggning = createHandlaggning();
      var identitet = ImmutableIdtyp.builder().typId("PERSONNR").varde("19901010-1234").build();

      Mockito.when(handlaggningAdapter.readHandlaggning(DEFAULT_HANDLAGGNING_INSTANCE_BASE_URL, handlaggningId))
            .thenReturn(handlaggning);
      Mockito.when(regelKompletteringService.isKompletteringRequired(Mockito.any())).thenReturn(true);
      Mockito.when(regelKompletteringService.getPrenumerationsIdentiteter(Mockito.any())).thenReturn(List.of(identitet));

      regelKafkaConnector.sendRegelRequest(DEFAULT_HANDLAGGNING_INSTANCE_BASE_URL, handlaggningId.toString());

      verify(identitetPrenumerationAdapter, timeout(5000)).createPrenumeration(Mockito.any());
      verify(oulUppgiftService, timeout(5000)).createOulUppgift(Mockito.any());
   }

   @Test
   @DisplayName("FRKOMP-FR-03.7: prenumeration is registered before OUL uppgift is created")
   void should_register_prenumeration_before_creating_oul_uppgift() throws Exception
   {
      var handlaggningId = UUID.randomUUID();
      var handlaggning = createHandlaggning();
      var identitet = ImmutableIdtyp.builder().typId("PERSONNR").varde("19901010-1234").build();

      Mockito.when(handlaggningAdapter.readHandlaggning(DEFAULT_HANDLAGGNING_INSTANCE_BASE_URL, handlaggningId))
            .thenReturn(handlaggning);
      Mockito.when(regelKompletteringService.isKompletteringRequired(Mockito.any())).thenReturn(true);
      Mockito.when(regelKompletteringService.getPrenumerationsIdentiteter(Mockito.any())).thenReturn(List.of(identitet));

      regelKafkaConnector.sendRegelRequest(DEFAULT_HANDLAGGNING_INSTANCE_BASE_URL, handlaggningId.toString());

      verify(oulUppgiftService, timeout(5000)).createOulUppgift(Mockito.any());
      var order = inOrder(identitetPrenumerationAdapter, oulUppgiftService);
      order.verify(identitetPrenumerationAdapter).createPrenumeration(Mockito.any());
      order.verify(oulUppgiftService).createOulUppgift(Mockito.any());
   }

   @Test
   @DisplayName("FRKOMP-FR-03.8: error response sent and OUL not created when createPrenumeration fails")
   void should_send_error_response_and_skip_oul_when_prenumeration_creation_fails() throws Exception
   {
      var handlaggningId = UUID.randomUUID();
      var handlaggning = createHandlaggning();
      var identitet = ImmutableIdtyp.builder().typId("PERSONNR").varde("19901010-1234").build();

      Mockito.when(handlaggningAdapter.readHandlaggning(DEFAULT_HANDLAGGNING_INSTANCE_BASE_URL, handlaggningId))
            .thenReturn(handlaggning);
      Mockito.when(regelKompletteringService.isKompletteringRequired(Mockito.any())).thenReturn(true);
      Mockito.when(regelKompletteringService.getPrenumerationsIdentiteter(Mockito.any())).thenReturn(List.of(identitet));
      Mockito
            .doThrow(new IdentitetPrenumerationException(IdentitetPrenumerationException.ErrorType.SERVICE_UNAVAILABLE,
                  "unavailable"))
            .when(identitetPrenumerationAdapter).createPrenumeration(Mockito.any());

      regelKafkaConnector.sendRegelRequest(DEFAULT_HANDLAGGNING_INSTANCE_BASE_URL, handlaggningId.toString());
      var response = regelKafkaConnector.waitForRegelResponse();

      assertEquals(Utfall.ERROR, response.getData().getUtfall());
      assertEquals(RegelFelkod.RIMFROST_OTHER, response.getData().getError().getFelkod());
      verify(oulUppgiftService, never()).createOulUppgift(Mockito.any());
   }

   @Test
   @DisplayName("FRKOMP-FR-01.4, FRKOMP-FR-04.4: Kafka response with Utfall=JA is sent on successful komplettering")
   void should_send_success_response_on_successful_done_handling() throws Exception
   {
      var handlaggning = createHandlaggning();
      var handlaggningId = handlaggning.id();

      Mockito.when(regelKompletteringService.isKompletteringRequired(Mockito.any())).thenReturn(false);
      Mockito.doNothing().when(oulUppgiftService).endOulUppgift(eq(DEFAULT_UPPGIFT_ID), Mockito.any());
      Mockito.doNothing().when(oulUppgiftService).cleanupCorrelation(handlaggningId);
      Mockito.when(handlaggningAdapter.updateHandlaggning(eq(DEFAULT_HANDLAGGNING_INSTANCE_BASE_URL), Mockito.any()))
            .thenReturn(Mockito.mock(HandlaggningUpdate.class));

      regelKompletteringRequestHandler.handleKompletteringDone(handlaggning);
      var response = regelKafkaConnector.waitForRegelResponse();

      assertEquals(Utfall.JA, response.getData().getUtfall());
      verify(regelKompletteringService).isKompletteringRequired(Mockito.any());
      verify(oulUppgiftService).endOulUppgift(eq(DEFAULT_UPPGIFT_ID), Mockito.any());
      verify(oulUppgiftService).cleanupCorrelation(handlaggningId);
      verify(handlaggningAdapter).updateHandlaggning(eq(DEFAULT_HANDLAGGNING_INSTANCE_BASE_URL), Mockito.any());
   }

   @Test
   @DisplayName("Uppgift with RegelUtfall=JA is sent on successful komplettering")
   void should_send_uppgift_regelutfall_on_successful_done_handling() throws Exception
   {
      var handlaggning = createHandlaggning();
      var handlaggningId = handlaggning.id();

      var captor = ArgumentCaptor.forClass(HandlaggningUpdate.class);

      Mockito.when(handlaggningAdapter.readHandlaggning(DEFAULT_HANDLAGGNING_INSTANCE_BASE_URL, handlaggningId))
            .thenReturn(handlaggning);
      Mockito.when(regelKompletteringService.isKompletteringRequired(Mockito.any())).thenReturn(false);
      Mockito.doNothing().when(oulUppgiftService).endOulUppgift(eq(DEFAULT_UPPGIFT_ID), Mockito.any());
      Mockito.doNothing().when(oulUppgiftService).cleanupCorrelation(handlaggningId);
      Mockito.when(handlaggningAdapter.updateHandlaggning(eq(DEFAULT_HANDLAGGNING_INSTANCE_BASE_URL), captor.capture()))
            .thenReturn(Mockito.mock(HandlaggningUpdate.class));

      regelKompletteringRequestHandler.handleKompletteringDone(handlaggning);

      var handlaggningUpdate = captor.getValue();
      assertNotNull(handlaggningUpdate.uppgift().regelutfall());
      assertEquals(Utfall.JA.getValue(), handlaggningUpdate.uppgift().regelutfall().varde());

      verify(regelKompletteringService).isKompletteringRequired(Mockito.any());
      verify(oulUppgiftService).endOulUppgift(eq(DEFAULT_UPPGIFT_ID), Mockito.any());
      verify(oulUppgiftService).cleanupCorrelation(handlaggningId);
      verify(handlaggningAdapter).updateHandlaggning(eq(DEFAULT_HANDLAGGNING_INSTANCE_BASE_URL), Mockito.any());
   }

   @Test
   @DisplayName("FRKOMP-FR-04.5: CorrelationDataReadException is thrown if correlation data is missing")
   void should_throw_correlation_data_read_exception_on_missing_data_at_done_handling() throws Exception
   {
      var handlaggning = createHandlaggning();
      var handlaggningId = handlaggning.id();

      Mockito.when(oulUppgiftService.getCorrelationData(handlaggningId)).thenReturn(null);

      assertThrows(CorrelationDataReadException.class,
            () -> regelKompletteringRequestHandler.handleKompletteringDone(handlaggning));
   }

   @Test
   @DisplayName("FRKOMP-FR-04.3: KompletteringIncompleteException is thrown if komplettering is not complete")
   void should_throw_komplettering_incomplete_exception_on_komplettering_still_required_at_done_handling() throws Exception
   {
      var handlaggning = createHandlaggning();

      Mockito.when(regelKompletteringService.isKompletteringRequired(Mockito.any())).thenReturn(true);

      assertThrows(KompletteringIncompleteException.class,
            () -> regelKompletteringRequestHandler.handleKompletteringDone(handlaggning));
   }

   @Test
   @DisplayName("EndOulUppgiftException is thrown on failure to end oul uppgift")
   void should_throw_end_oul_uppgift_exception_on_oul_uppgift_end_failure_at_done_handling() throws Exception
   {
      var handlaggning = createHandlaggning();

      Mockito.when(regelKompletteringService.isKompletteringRequired(Mockito.any())).thenReturn(false);
      Mockito.doThrow(new OulServiceException(OulServiceException.ErrorType.UNEXPECTED_ERROR, "")).when(oulUppgiftService)
            .endOulUppgift(eq(DEFAULT_UPPGIFT_ID), Mockito.any());

      assertThrows(EndOulUppgiftException.class, () -> regelKompletteringRequestHandler.handleKompletteringDone(handlaggning));
   }

   @Test
   @DisplayName("FRKOMP-FR-04.8: 404 end fault is treated as 200 at end oul uppgift")
   void should_not_throw_end_oul_uppgift_exception_on_oul_uppgift_end_failure_with_404_at_done_handling() throws Exception
   {
      var handlaggning = createHandlaggning();

      Mockito.when(regelKompletteringService.isKompletteringRequired(Mockito.any())).thenReturn(false);
      Mockito.doThrow(new OulServiceException(OulServiceException.ErrorType.NOT_FOUND, "")).when(oulUppgiftService)
            .endOulUppgift(eq(DEFAULT_UPPGIFT_ID), Mockito.any());

      regelKompletteringRequestHandler.handleKompletteringDone(handlaggning);

      var response = regelKafkaConnector.waitForRegelResponse();
      assertEquals(Utfall.JA, response.getData().getUtfall());
   }

   @Test
   @DisplayName("FRKOMP-FR-10.1, FRKOMP-NFR-01.3: deletePrenumeration is called with handlaggningId on successful done")
   void should_delete_prenumeration_on_successful_done_handling() throws Exception
   {
      var handlaggning = createHandlaggning();
      var handlaggningId = handlaggning.id();

      Mockito.when(regelKompletteringService.isKompletteringRequired(Mockito.any())).thenReturn(false);

      regelKompletteringRequestHandler.handleKompletteringDone(handlaggning);

      verify(identitetPrenumerationAdapter).deletePrenumeration(handlaggningId);
   }

   @Test
   @DisplayName("FRKOMP-FR-10.2: NOT_FOUND from deletePrenumeration is treated as success")
   void should_not_fail_on_not_found_when_deleting_prenumeration() throws Exception
   {
      var handlaggning = createHandlaggning();

      Mockito.when(regelKompletteringService.isKompletteringRequired(Mockito.any())).thenReturn(false);
      Mockito.doThrow(new IdentitetPrenumerationException(IdentitetPrenumerationException.ErrorType.NOT_FOUND, "not found"))
            .when(identitetPrenumerationAdapter).deletePrenumeration(Mockito.any());

      regelKompletteringRequestHandler.handleKompletteringDone(handlaggning);

      var response = regelKafkaConnector.waitForRegelResponse();
      assertEquals(Utfall.JA, response.getData().getUtfall());
   }

   @Test
   @DisplayName("FRKOMP-FR-10.3: errors from deletePrenumeration are logged but do not interrupt the flow")
   void should_not_fail_on_error_when_deleting_prenumeration() throws Exception
   {
      var handlaggning = createHandlaggning();

      Mockito.when(regelKompletteringService.isKompletteringRequired(Mockito.any())).thenReturn(false);
      Mockito.doThrow(
            new IdentitetPrenumerationException(IdentitetPrenumerationException.ErrorType.SERVICE_UNAVAILABLE, "unavailable"))
            .when(identitetPrenumerationAdapter).deletePrenumeration(Mockito.any());

      regelKompletteringRequestHandler.handleKompletteringDone(handlaggning);

      var response = regelKafkaConnector.waitForRegelResponse();
      assertEquals(Utfall.JA, response.getData().getUtfall());
   }

   @Test
   @DisplayName("Handlaggning update failure does not throw exception")
   void should_not_throw_on_handlaggning_update_failure_at_done_handling() throws Exception
   {
      var handlaggning = createHandlaggning();
      var handlaggningId = handlaggning.id();

      Mockito.when(regelKompletteringService.isKompletteringRequired(Mockito.any())).thenReturn(false);
      Mockito.doNothing().when(oulUppgiftService).endOulUppgift(eq(DEFAULT_UPPGIFT_ID), Mockito.any());
      Mockito.doNothing().when(oulUppgiftService).cleanupCorrelation(handlaggningId);
      Mockito.when(handlaggningAdapter.updateHandlaggning(eq(DEFAULT_HANDLAGGNING_INSTANCE_BASE_URL), Mockito.any()))
            .thenThrow(new RuntimeException());

      regelKompletteringRequestHandler.handleKompletteringDone(handlaggning);
      var response = regelKafkaConnector.waitForRegelResponse();

      assertEquals(Utfall.JA, response.getData().getUtfall());
      verify(regelKompletteringService).isKompletteringRequired(Mockito.any());
      verify(oulUppgiftService).endOulUppgift(eq(DEFAULT_UPPGIFT_ID), Mockito.any());
      verify(oulUppgiftService).cleanupCorrelation(handlaggningId);
   }
}
