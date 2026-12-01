package se.fk.rimfrost.framework.regel.komplettering.logic;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import se.fk.rimfrost.framework.handlaggning.exception.HandlaggningException;
import se.fk.rimfrost.framework.handlaggning.model.Handlaggning;
import se.fk.rimfrost.framework.handlaggning.model.ImmutableHandlaggningUpdate;
import se.fk.rimfrost.framework.handlaggning.model.ImmutableRegelutfall;
import se.fk.rimfrost.framework.handlaggning.model.ImmutableUppgift;
import se.fk.rimfrost.framework.identitetprenumeration.adapter.IdentitetPrenumerationAdapter;
import se.fk.rimfrost.framework.identitetprenumeration.exception.IdentitetPrenumerationException;
import se.fk.rimfrost.framework.identitetprenumeration.model.ImmutableCreatePrenumerationRequest;
import se.fk.rimfrost.framework.identitetprenumeration.model.ImmutableIdtyp;
import se.fk.rimfrost.framework.referensdata.ErbjudandeReferensdataInterface;
import se.fk.rimfrost.framework.regel.RegelErrorInformation;
import se.fk.rimfrost.framework.regel.Utfall;
import se.fk.rimfrost.framework.regel.error.RegelFelkod;
import se.fk.rimfrost.framework.regel.integration.kafka.RegelResponseException;
import se.fk.rimfrost.framework.regel.integration.kafka.dto.ImmutableRegelResponse;
import se.fk.rimfrost.framework.regel.komplettering.logic.exception.CorrelationDataReadException;
import se.fk.rimfrost.framework.regel.komplettering.logic.exception.EndOulUppgiftException;
import se.fk.rimfrost.framework.regel.komplettering.logic.exception.KompletteringIncompleteException;
import se.fk.rimfrost.framework.regel.logic.RegelCancelledException;
import se.fk.rimfrost.framework.regel.logic.RegelRequestHandlerBase;
import se.fk.rimfrost.framework.regel.logic.dto.RegelDataRequest;
import se.fk.rimfrost.framework.regel.logic.entity.CloudEventData;
import se.fk.rimfrost.framework.regel.oul.logic.CloudEventAttributesMapper;
import se.fk.rimfrost.framework.regel.oul.logic.OulUppgiftService;
import se.fk.rimfrost.framework.regel.oul.logic.entity.Erbjudande;
import se.fk.rimfrost.framework.regel.oul.logic.entity.ImmutableErbjudande;
import se.fk.rimfrost.framework.regel.oul.logic.entity.ImmutableOulUppgiftSpec;
import se.fk.rimfrost.framework.regel.oul.logic.entity.OulCorrelationData;
import se.fk.rimfrost.framework.regel.oul.logic.exception.OulServiceException;
import se.fk.rimfrost.framework.regel.presentation.kafka.RegelRequestHandlerInterface;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

@ApplicationScoped
public class RegelKompletteringRequestHandler extends RegelRequestHandlerBase
      implements RegelRequestHandlerInterface, RegelKompletteringDoneHandler
{
   private static final Logger LOGGER = LoggerFactory.getLogger(RegelKompletteringRequestHandler.class);

   private static final String AVSLUTAD = "AVSLUTAD";

   @Inject
   ErbjudandeReferensdataInterface erbjudandeReferensdata;

   @Inject
   OulUppgiftService oulUppgiftService;

   @Inject
   RegelKompletteringService<?> regelKompletteringService;

   @Inject
   IdentitetPrenumerationAdapter identitetPrenumerationAdapter;

   @ConfigProperty(name = "identitetprenumeration.reply-to-topic")
   Optional<String> identitetPrenumerationReplyToTopic;

   @Override
   public void handleRegelRequest(RegelDataRequest request)
   {
      CloudEventData cloudEvent = null;
      try
      {
         cloudEvent = createCloudEvent(request);
         var handlaggning = getHandlaggning(request.handlaggningInstanceBaseUrl(), request.handlaggningId(), cloudEvent);
         var erbjudandeNamn = erbjudandeReferensdata.getErbjudandeNamn(handlaggning.yrkande().ingangtypId());

         if (!regelKompletteringService.isKompletteringRequired(handlaggning))
         {
            LOGGER.info("Komplettering not required for handlaggningId: {}. Sending early response.", request.handlaggningId());
            sendRegelSuccessResponse(request.handlaggningId(), cloudEvent, Utfall.JA);
            return;
         }

         LOGGER.info("Komplettering required for handlaggningId: {}. Creating uppgift.", request.handlaggningId());

         createPrenumerationIfRequired(handlaggning);

         var spec = ImmutableOulUppgiftSpec.builder()
               .handlaggningId(request.handlaggningId())
               .handlaggning(handlaggning)
               .cloudEventData(cloudEvent)
               .cloudEventAttributes(CloudEventAttributesMapper.toAttributes(cloudEvent))
               .regel(regelConfig.getSpecifikation().getNamn())
               .beskrivning(regelConfig.getSpecifikation().getUppgiftbeskrivning())
               .verksamhetslogik(regelConfig.getSpecifikation().getVerksamhetslogik())
               .roll(regelConfig.getSpecifikation().getRoll())
               .url(regelConfig.getUppgift().getPath())
               .erbjudande(buildErbjudande(handlaggning.yrkande().ingangtypId(), erbjudandeNamn))
               .aktivitetId(request.aktivitetId())
               .processvyUrl(request.processvyUrl())
               .uppgiftSpecifikationId(regelConfig.getSpecifikation().getId())
               .uppgiftSpecifikationVersion(regelConfig.getSpecifikation().getVersion())
               .assignable(false)
               .handlaggningInstanceBaseUrl(request.handlaggningInstanceBaseUrl())
               .build();

         oulUppgiftService.createOulUppgift(spec);
      }
      catch (Exception e)
      {
         LOGGER.error("Regel run cancelled due to error", e);
         var regelErrorInformation = buildRegelErrorInformation(RegelFelkod.RIMFROST_OTHER,
               "Regel failed due to unexpected internal error. Handlaggning id: " + request.handlaggningId());
         if (e instanceof RegelCancelledException ex)
         {
            regelErrorInformation = ex.getRegelErrorInformation();
         }
         trySendErrorResponse(request.handlaggningId(), cloudEvent, regelErrorInformation);
      }
   }

   @Override
   public void handleKompletteringDone(Handlaggning handlaggning)
   {
      OulCorrelationData correlation = oulUppgiftService.getCorrelationData(handlaggning.id());

      if (correlation == null)
      {
         LOGGER.error("Failed to read correlation data in handleKompletteringDone for handlaggningId: {}", handlaggning.id());
         throw new CorrelationDataReadException("Failed to read correlation data for handlaggningId: " + handlaggning.id());
      }

      if (regelKompletteringService.isKompletteringRequired(handlaggning))
      {
         throw new KompletteringIncompleteException();
      }

      try
      {
         oulUppgiftService.endOulUppgift(correlation.oulUppgiftId(), "Uppgift klar");
      }
      catch (OulServiceException e)
      {
         if (e.getErrorType() != OulServiceException.ErrorType.NOT_FOUND)
         {
            LOGGER.error("Error in handleKompletteringDone() while trying to end operativ uppgift for handlaggningId: {}",
                  handlaggning.id(), e);
            throw new EndOulUppgiftException(e.getMessage(), e);
         }
      }

      var utfall = Utfall.JA;

      sendRegelSuccessResponse(handlaggning.id(), correlation.cloudEventData(), utfall);

      deletePrenumeration(handlaggning.id());

      oulUppgiftService.cleanupCorrelation(handlaggning.id());

      var uppgift = correlation.uppgift();
      var updatedUppgift = ImmutableUppgift.builder()
            .from(uppgift)
            .version(uppgift.version() + 1)
            .uppgiftStatus(AVSLUTAD)
            .utfordTS(OffsetDateTime.now())
            .regelutfall(ImmutableRegelutfall.builder().varde(utfall.getValue()).build())
            .build();
      var handlaggningUpdate = ImmutableHandlaggningUpdate.builder()
            .handlaggning(handlaggning)
            .uppgift(updatedUppgift)
            .build();
      try
      {
         handlaggningAdapter.updateHandlaggning(correlation.handlaggningInstanceBaseUrl(), handlaggningUpdate);
      }
      catch (HandlaggningException e)
      {
         if (e.getErrorType() == HandlaggningException.ErrorType.CONFLICT)
         {
            LOGGER.error(
                  "Version conflict error in handleKompletteringDone() while updating handlaggning for id: {}. Programming fault? — RegelResponse already sent, ignoring failure",
                  handlaggning.id(), e);
         }
         else
         {
            LOGGER.error(
                  "Error in handleKompletteringDone() while updating handlaggning for id: {} — RegelResponse already sent, ignoring failure",
                  handlaggning.id(), e);
         }
      }
      catch (Exception e)
      {
         LOGGER.error(
               "Error in handleKompletteringDone() while updating handlaggning for id: {} — RegelResponse already sent, ignoring failure",
               handlaggning.id(), e);
      }
   }

   /**
    * Registers a prenumeration if the regel returns a non-empty list of identities (FRKOMP-FR-03.7).
    * Throws if registration fails, causing the caller to send an error response instead of creating
    * the OUL uppgift (FRKOMP-FR-03.8).
    */
   private void createPrenumerationIfRequired(Handlaggning handlaggning)
         throws IdentitetPrenumerationException
   {
      var identiteter = regelKompletteringService.getPrenumerationsIdentiteter(handlaggning);
      if (identiteter.isEmpty())
      {
         return;
      }
      var replyTo = identitetPrenumerationReplyToTopic.orElseThrow(
            () -> new IllegalStateException("identitetprenumeration.reply-to-topic is not configured"));
      var adapterIdentiteter = identiteter.stream()
            .map(id -> ImmutableIdtyp.builder().typId(id.typId()).varde(id.varde()).build())
            .toList();
      var prenumerationRequest = ImmutableCreatePrenumerationRequest.builder()
            .prenumerationId(handlaggning.id())
            .identiteter(adapterIdentiteter)
            .replyTo(replyTo)
            .build();
      identitetPrenumerationAdapter.createPrenumeration(prenumerationRequest);
      LOGGER.info("Prenumeration registered for handlaggningId: {}", handlaggning.id());
   }

   /**
    * Deregisters the prenumeration for the given handlaggningId (FRKOMP-FR-10.1).
    * NOT_FOUND is treated as success (FRKOMP-FR-10.2).
    * Other errors are logged but do not interrupt the flow (FRKOMP-FR-10.3).
    */
   private void deletePrenumeration(UUID handlaggningId)
   {
      try
      {
         identitetPrenumerationAdapter.deletePrenumeration(handlaggningId);
         LOGGER.info("Prenumeration deregistered for handlaggningId: {}", handlaggningId);
      }
      catch (IdentitetPrenumerationException e)
      {
         if (e.getErrorType() == IdentitetPrenumerationException.ErrorType.NOT_FOUND)
         {
            LOGGER.info("Prenumeration not found for handlaggningId: {}, treating as already deregistered", handlaggningId);
         }
         else
         {
            LOGGER.error("Failed to deregister prenumeration for handlaggningId: {}", handlaggningId, e);
         }
      }
   }

   private void sendRegelSuccessResponse(UUID handlaggningId,
         CloudEventData cloudEventData,
         Utfall utfall)
   {
      try
      {
         var regelResponse = ImmutableRegelResponse.builder()
               .id(cloudEventData.id())
               .handlaggningId(handlaggningId)
               .kogitoparentprociid(cloudEventData.kogitoparentprociid())
               .kogitorootprociid(cloudEventData.kogitorootprociid())
               .kogitoprocid(cloudEventData.kogitoprocid())
               .kogitorootprocid(cloudEventData.kogitorootprocid())
               .kogitoprocinstanceid(cloudEventData.kogitoprocinstanceid())
               .kogitoprocist(cloudEventData.kogitoprocist())
               .kogitoprocversion(cloudEventData.kogitoprocversion())
               .utfall(utfall)
               .type(cloudEventData.type())
               .source(cloudEventData.source())
               .build();
         regelKafkaProducer.sendRegelResponse(regelResponse);
      }
      catch (RegelResponseException e)
      {
         LOGGER.error("Failed to send regel response for handlaggning. handlaggningId: {}, utfall: {}",
               handlaggningId, utfall, e);
      }
   }

   private RegelErrorInformation buildRegelErrorInformation(String felkod, String meddelande)
   {
      var info = new RegelErrorInformation();
      info.setFelkod(felkod);
      info.setFelmeddelande(meddelande);
      return info;
   }

   private Erbjudande buildErbjudande(String id, String namn)
   {
      return ImmutableErbjudande.builder()
            .id(id)
            .namn(namn)
            .build();
   }

   private void trySendErrorResponse(UUID handlaggningId, CloudEventData cloudEventData,
         RegelErrorInformation regelErrorInformation)
   {
      try
      {
         sendErrorResponse(handlaggningId, cloudEventData, regelErrorInformation);
      }
      catch (Exception e)
      {
         LOGGER.error("Failed to send error response for handlaggning id: {}", handlaggningId, e);
      }
   }
}
