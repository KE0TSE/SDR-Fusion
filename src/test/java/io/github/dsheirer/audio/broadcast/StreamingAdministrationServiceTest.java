/*
 * *****************************************************************************
 * Copyright (C) 2026 Dennis Sheirer
 * *****************************************************************************
 */
package io.github.dsheirer.audio.broadcast;

import static org.junit.jupiter.api.Assertions.*;
import io.github.dsheirer.alias.*;
import io.github.dsheirer.alias.id.talkgroup.Talkgroup;
import io.github.dsheirer.alias.id.talkgroup.TalkgroupRange;
import io.github.dsheirer.alias.id.broadcast.BroadcastChannel;
import io.github.dsheirer.audio.broadcast.p25.P25ReflectorConfiguration;
import io.github.dsheirer.audio.broadcast.rdioscanner.RdioScannerConfiguration;
import io.github.dsheirer.configuration.ConfigurationManager;
import io.github.dsheirer.configuration.ChannelConfigurationSnapshot;
import io.github.dsheirer.controller.channel.Channel;
import io.github.dsheirer.module.decode.nbfm.DecodeConfigNBFM;
import io.github.dsheirer.module.decode.p25.phase1.DecodeConfigP25Phase1;
import io.github.dsheirer.source.config.SourceConfigTuner;
import io.github.dsheirer.database.*;
import io.github.dsheirer.database.configuration.ConfigurationDatabaseStore;
import io.github.dsheirer.eventbus.MyEventBus;
import io.github.dsheirer.preference.UserPreferences;
import io.github.dsheirer.preference.directory.DirectoryPreference;
import io.github.dsheirer.protocol.Protocol;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StreamingAdministrationServiceTest
{
    @TempDir Path temporary;

    @Test void rdioAddressesAcceptBaseUrlsAndPreserveExplicitUploadRoutes()
    {
        var template=StreamingConfigurationCodec.template("RDIOSCANNER_CALL");
        assertEquals("http://localhost/api/call-upload",StreamingConfigurationCodec.view(template).settings().get("host"));
        assertEquals("http://localhost/api/call-upload",
            StreamingConfigurationCodec.apply(template,Map.of("name","Default Rdio")).getHost());
        Map<String,String> addresses=Map.of(
            "http://example.invalid:8080","http://example.invalid:8080/api/call-upload",
            "http://example.invalid:8080/","http://example.invalid:8080/api/call-upload",
            "https://example.invalid","https://example.invalid/api/call-upload",
            "https://Example.invalid:9443/","https://Example.invalid:9443/api/call-upload",
            "http://[2001:db8::1]:8080/","http://[2001:db8::1]:8080/api/call-upload",
            "https://example.invalid/api/call-upload","https://example.invalid/api/call-upload",
            "https://example.invalid/receiver/api/call-upload","https://example.invalid/receiver/api/call-upload",
            "https://example.invalid/custom-ingest/","https://example.invalid/custom-ingest/",
            "https://example.invalid/receiver%2Fone/ingest","https://example.invalid/receiver%2Fone/ingest");
        addresses.forEach((address,expected) -> {
            var saved=StreamingConfigurationCodec.apply(template,Map.of("name","Rdio","host",address));
            assertEquals(expected,saved.getHost(),address);
            assertEquals(expected,StreamingConfigurationCodec.apply(saved,Map.of("host",expected)).getHost(),
                "Saving an explicit upload route must be idempotent");
        });
        var existing=new RdioScannerConfiguration();
        existing.setName("Existing Rdio");
        existing.setHost("https://example.invalid/");
        assertEquals("https://example.invalid/",StreamingConfigurationCodec.apply(existing,Map.of("name","Renamed")).getHost(),
            "An unrelated edit must not silently change an existing destination address");
        assertEquals("https://example.invalid/",StreamingConfigurationCodec.apply(
            StreamingConfigurationCodec.template("OPENMHZ"),Map.of("name","OpenMHz","host","https://example.invalid/")).getHost());
        for(String address: List.of("https://user:password@example.invalid/", "https://example.invalid/?key=fixture",
            "https://example.invalid/#fragment"))
        {
            assertThrows(IllegalArgumentException.class,() -> StreamingConfigurationCodec.apply(template,
                Map.of("name","Invalid Rdio","host",address)),address);
        }
        String longBase="https://" + "a".repeat(1016);
        assertThrows(IllegalArgumentException.class,() -> StreamingConfigurationCodec.apply(template,
            Map.of("name","Long Rdio","host",longBase)), "Completing a base address must respect the URL length limit");
    }

    @Test void rdioUploadUrlPersistsAndUnrelatedEditsRetainCredentials() throws Exception
    {
        Path root=temporary.resolve("rdio-upload-url");
        Path database=SdrTrunkDatabasePath.getDatabasePath(root);
        SdrTrunkTestDatabase.create(database);
        ConfigurationManager manager=new ConfigurationManager(new TestPreferences(root),null,new AliasModel(),null);
        try
        {
            manager.init();
            var service=new StreamingAdministrationService(manager);
            var created=service.save(null,"RDIOSCANNER_CALL",Map.of("name","Rdio","host","https://example.invalid:9443/",
                "api_key","fixture-rdio-secret","system_id",42),null);
            var stored=(RdioScannerConfiguration)new ConfigurationDatabaseStore(database).load().broadcastConfigurations().getFirst();
            assertEquals("https://example.invalid:9443/api/call-upload",stored.getHost());
            assertEquals(stored.getHost(),service.get(created.configurationId()).destination().settings().get("host"));
            service.save(created.configurationId(),"RDIOSCANNER_CALL",Map.of("name","Renamed Rdio"),created.editRevision());
            var renamed=(RdioScannerConfiguration)new ConfigurationDatabaseStore(database).load().broadcastConfigurations().getFirst();
            assertEquals("Renamed Rdio",renamed.getName());
            assertEquals(stored.getHost(),renamed.getHost());
            assertEquals("fixture-rdio-secret",renamed.getApiKey());
            assertEquals(42,renamed.getSystemID());
            assertFalse(service.get(created.configurationId()).toString().contains("fixture-rdio-secret"));
            var defaults=service.save(null,"RDIOSCANNER_CALL",Map.of("name","Default Rdio"),null);
            assertEquals("http://localhost/api/call-upload",service.get(defaults.configurationId()).destination().settings().get("host"));
        }
        finally { manager.flushConfiguration();MyEventBus.getGlobalEventBus().unregister(manager.getChannelProcessingManager()); }
    }

    @Test void everyProviderRetainsIdentityAndSecretsWithoutReturningThem() throws Exception
    {
        assertEquals(10, StreamingConfigurationCodec.providers().size());
        for(var provider: StreamingConfigurationCodec.providers())
        {
            var original=StreamingConfigurationCodec.template(provider.id());
            Map<String,Object> changes=new HashMap<>();
            changes.put("name","Test " + provider.id());
            if(provider.id().equals("P25_REFLECTOR"))
            {
                var publication = provider.fields().stream().filter(field -> field.key().equals("publish_aliases")).findFirst().orElseThrow();
                assertEquals("Publish radio aliases", publication.label());
                assertEquals("boolean", publication.type());
                assertFalse(publication.advanced());
                assertThrows(IllegalArgumentException.class, () -> StreamingConfigurationCodec.apply(original,
                    Map.of("name", "Reflector", "publish_aliases", "true")));
                assertTrue(provider.fields().stream().noneMatch(field -> field.type().equals("password") ||
                    field.key().equals("host") || field.key().equals("maximum_recording_age")));
                assertThrows(IllegalArgumentException.class, () -> StreamingConfigurationCodec.apply(original,
                    Map.of("name", "Reflector", "first_udp_port", 50000, "last_udp_port", 40000)));
                continue;
            }
            assertTrue(provider.fields().stream().noneMatch(field -> field.key().equals("publish_aliases")));
            String secret=provider.fields().stream().filter(field -> field.type().equals("password")).findFirst().orElseThrow().key();
            changes.put(secret,"test-secret-not-for-browser");
            boolean configurableAge=provider.fields().stream().anyMatch(field -> field.key().equals("maximum_recording_age"));
            if(configurableAge) changes.put("maximum_recording_age",123456L);
            var saved=StreamingConfigurationCodec.apply(original,changes);
            var renamed=StreamingConfigurationCodec.apply(saved,Map.of("name","Renamed"));
            assertEquals(original.getConfigurationId(),renamed.getConfigurationId());
            assertEquals(configurableAge ? 123456L : original.getMaximumRecordingAge(),renamed.getMaximumRecordingAge());
            assertEquals(Set.of(secret),StreamingConfigurationCodec.view(renamed).configuredCredentials());
            assertFalse(StreamingConfigurationCodec.view(renamed).settings().containsKey(secret));
            assertFalse(StreamingConfigurationCodec.view(renamed).toString().contains("test-secret-not-for-browser"));
            assertThrows(IllegalArgumentException.class,() -> StreamingConfigurationCodec.apply(saved,Map.of("configuration_id","other")));
            assertThrows(IllegalArgumentException.class,() -> StreamingConfigurationCodec.apply(saved,Map.of("maximum_recording_age",1.5)));
        }
    }

    @Test void durableCommandsProtectReferencesAndFailedSavesDoNotChangeRuntime() throws Exception
    {
        Path root=temporary.resolve("receiver");
        Path database=SdrTrunkDatabasePath.getDatabasePath(root);
        SdrTrunkTestDatabase.create(database);
        ConfigurationManager manager=new ConfigurationManager(new TestPreferences(root),null,new AliasModel(),null);
        try
        {
            manager.init();
            StreamingAdministrationService streams=new StreamingAdministrationService(manager);
            var created=streams.save(null,"BROADCASTIFY_CALL",Map.of("name","Calls","api_key","secret-value","system_id",42),null);
            String id=created.configurationId();
            var stored=new ConfigurationDatabaseStore(database).load().broadcastConfigurations().getFirst();
            assertEquals(id,stored.getConfigurationId());
            assertEquals("Calls",stored.getName());
            assertThrows(StreamingAdministrationService.StaleRevisionException.class,() -> streams.save(id,"BROADCASTIFY_CALL",Map.of("name","Stale"),"old-collection-revision"));
            AliasAdministrationService aliases=AliasAdministrationServiceTestSupport.create(manager);
            long listId=aliases.createAliasList("County",AliasListFamily.P25).aliasListId();
            Alias alias=new Alias("Dispatch");
            alias.setAliasListDefinition(manager.getAliasModel().aliasListDefinitions().stream().filter(list -> list.getId()==listId).findFirst().orElseThrow());
            alias.setMatchIdentifier(new Talkgroup(Protocol.APCO25,101));
            long aliasId=aliases.createAlias(alias).aliasIds().getFirst();
            streams.assign(id,List.of(aliasId),List.of(),streams.aliases(id,"",false,0,50).revision());
            assertTrue(streams.aliases(id,"Dispatch",false,0,50).items().getFirst().assigned());
            assertThrows(IllegalArgumentException.class,() -> streams.delete(id,streams.get(id).editRevision()));
            var renamed=streams.save(id,"BROADCASTIFY_CALL",Map.of("name","County Calls"),streams.get(id).editRevision());
            assertTrue(manager.getAliasModel().getAliases().getFirst().hasBroadcastConfiguration(id));
            assertFalse(streams.get(id).toString().contains("secret-value"));
            try(Connection connection=SdrTrunkDatabase.open(database);var statement=connection.createStatement())
            {
                statement.execute("CREATE TRIGGER fail_stream_update BEFORE UPDATE ON configuration_broadcast_stream BEGIN SELECT RAISE(ABORT, 'test failure'); END");
            }
            assertThrows(ConfigurationManager.ConfigurationCommitException.class,() -> streams.save(id,"BROADCASTIFY_CALL",Map.of("name","Must not publish"),renamed.editRevision()));
            assertEquals("County Calls",manager.getBroadcastModel().getBroadcastConfiguration(id).getName());
            assertEquals("County Calls",new ConfigurationDatabaseStore(database).load().broadcastConfigurations().getFirst().getName());
            assertEquals(renamed.editRevision(),streams.get(id).editRevision());
            try(Connection connection=SdrTrunkDatabase.open(database);var statement=connection.createStatement()) { statement.execute("DROP TRIGGER fail_stream_update"); }
            streams.assign(id,List.of(),List.of(aliasId),streams.aliases(id,"",false,0,50).revision());
            var defaults=manager.createDetachedAliasConfigurationSnapshot();
            defaults.definitions().stream().filter(list -> list.getId()==listId).findFirst().orElseThrow()
                .setNewAliasBehavior(new NewAliasBehavior(false,List.of(new io.github.dsheirer.alias.id.broadcast.BroadcastChannel(id,"County Calls"))));
            manager.commitAndPublishAliasConfiguration(defaults,
                new ConfigurationManager.AliasConfigurationPublication(Set.of(),true,false,false));
            assertEquals(1,streams.get(id).references().aliasLists().size());
            assertThrows(IllegalArgumentException.class,() -> streams.delete(id,streams.get(id).editRevision()));
            defaults=manager.createDetachedAliasConfigurationSnapshot();
            defaults.definitions().stream().filter(list -> list.getId()==listId).findFirst().orElseThrow()
                .setNewAliasBehavior(NewAliasBehavior.DEFAULT);
            manager.commitAndPublishAliasConfiguration(defaults,
                new ConfigurationManager.AliasConfigurationPublication(Set.of(),true,false,false));
            streams.delete(id,streams.get(id).editRevision());
            assertTrue(streams.catalog().destinations().isEmpty());
            assertTrue(new ConfigurationDatabaseStore(database).load().broadcastConfigurations().isEmpty());
        }
        finally { manager.flushConfiguration();MyEventBus.getGlobalEventBus().unregister(manager.getChannelProcessingManager()); }
    }

    @Test void destinationEditsIgnoreOtherConfigurationAndRuntimeChangesButProtectTheSameDestination() throws Exception
    {
        Path root=temporary.resolve("scoped-edits");
        Path database=SdrTrunkDatabasePath.getDatabasePath(root);
        SdrTrunkTestDatabase.create(database);
        ConfigurationManager manager=new ConfigurationManager(new TestPreferences(root),null,new AliasModel(),null);
        try
        {
            manager.init();
            var streams=new StreamingAdministrationService(manager);
            String id=streams.save(null,"BROADCASTIFY_CALL",Map.of("name","Primary","api_key","first-secret"),null).configurationId();
            String baseline=streams.get(id).editRevision();
            long catalogBaseline=manager.getStreamingConfigurationRevision();
            String other=streams.save(null,"BROADCASTIFY_CALL",Map.of("name","Archive"),null).configurationId();
            streams.save(other,"BROADCASTIFY_CALL",Map.of("host","https://example.invalid/calls"),streams.get(other).editRevision());
            AliasAdministrationService aliases=AliasAdministrationServiceTestSupport.create(manager);
            long listId=aliases.createAliasList("County analog",AliasListFamily.NBFM).aliasListId();
            Channel channel=new Channel("Monitoring");
            channel.setAliasListDefinition(manager.getAliasModel().getAliasListDefinition(listId));
            channel.setDecodeConfiguration(new DecodeConfigNBFM());
            SourceConfigTuner source=new SourceConfigTuner(); source.setFrequency(155_000_000L);
            channel.setSourceConfiguration(source);
            manager.commitAndPublishChannelConfiguration(new ChannelConfigurationSnapshot(List.of(channel)),Set.of(channel.getConfigurationId()),false);
            io.github.dsheirer.controller.channel.ChannelTestAccess.setProcessing(manager.getChannelModel().getChannels().getFirst(), true);
            ConfiguredBroadcast configured = manager.getBroadcastModel().getConfiguredBroadcasts().stream()
                .filter(item->item.getBroadcastConfiguration().getConfigurationId().equals(id)).findFirst().orElseThrow();
            var sender = new AbstractAudioBroadcaster<BroadcastConfiguration>(configured.getBroadcastConfiguration()) {
                @Override public void start() {}
                @Override public void stop() {}
                @Override public void dispose() {}
                @Override public void receive(AudioRecording recording) {}
                @Override public int getAudioQueueSize() { return 0; }
            };
            configured.setAudioBroadcaster(sender);
            sender.setBroadcastState(BroadcastState.CONNECTING);
            assertNotEquals(catalogBaseline,manager.getStreamingConfigurationRevision());
            assertEquals(baseline,streams.get(id).editRevision(), "unrelated edits and runtime events preserve the destination baseline");
            var saved=streams.save(id,"BROADCASTIFY_CALL",Map.of("name","Updated primary"),baseline);
            assertEquals("Updated primary",streams.get(id).destination().settings().get("name"));
            assertEquals(2,new ConfigurationDatabaseStore(database).load().broadcastConfigurations().size());
            assertThrows(StreamingAdministrationService.StaleRevisionException.class,()->
                streams.save(id,"BROADCASTIFY_CALL",Map.of("name","Old editor"),baseline));
            assertThrows(StreamingAdministrationService.StaleRevisionException.class,()->streams.delete(id,baseline));
            assertThrows(StreamingAdministrationService.StaleRevisionException.class,()->
                streams.save(id,"BROADCASTIFY_CALL",Map.of("name","No baseline"),null));
            var credentials=streams.save(id,"BROADCASTIFY_CALL",Map.of("api_key","replacement-secret"),saved.editRevision());
            assertNotEquals(saved.editRevision(),credentials.editRevision(), "secret replacement is a saved-content conflict too");
            assertThrows(StreamingAdministrationService.StaleRevisionException.class,()->
                streams.save(id,"BROADCASTIFY_CALL",Map.of("name","Overwrites newer credential"),saved.editRevision()));
            assertFalse(streams.get(id).toString().contains("replacement-secret"));
            assertThrows(IllegalArgumentException.class,()->streams.save(null,"BROADCASTIFY_CALL",Map.of("name","Archive"),null));
            assertEquals(2,streams.catalog().destinations().size(), "create still checks fresh duplicate names");
            streams.delete(other,streams.get(other).editRevision());
            streams.save(id,"BROADCASTIFY_CALL",Map.of("name","Final primary"),credentials.editRevision());
        }
        finally { manager.flushConfiguration();MyEventBus.getGlobalEventBus().unregister(manager.getChannelProcessingManager()); }
    }

    @Test void destinationSaveValidatesCurrentSiteDependenciesInsteadOfRejectingAnUnrelatedVersion() throws Exception
    {
        Path root=temporary.resolve("fresh-site-selection");
        SdrTrunkTestDatabase.create(SdrTrunkDatabasePath.getDatabasePath(root));
        ConfigurationManager manager=new ConfigurationManager(new TestPreferences(root),null,new AliasModel(),null);
        try
        {
            manager.init();
            AliasAdministrationService aliases=AliasAdministrationServiceTestSupport.create(manager);
            long listId=aliases.createAliasList("County",AliasListFamily.P25).aliasListId();
            long otherList=aliases.createAliasList("Regional",AliasListFamily.P25).aliasListId();
            Channel channel=new Channel("County site");
            channel.setAliasListDefinition(manager.getAliasModel().getAliasListDefinition(listId));
            channel.setDecodeConfiguration(new DecodeConfigP25Phase1());
            SourceConfigTuner source=new SourceConfigTuner(); source.setFrequency(851_000_000L);
            channel.setSourceConfiguration(source);
            manager.commitAndPublishChannelConfiguration(new ChannelConfigurationSnapshot(List.of(channel)),Set.of(channel.getConfigurationId()),false);
            var streams=new StreamingAdministrationService(manager);
            String id=streams.save(null,"BROADCASTIFY_CALL_SITE",Map.of("name","County site calls","api_key","fixture-key",
                "system_id",42,"alias_list_id",listId,"channel_configuration_id",channel.getConfigurationId()),null).configurationId();
            String baseline=streams.get(id).editRevision();
            assertEquals(1,streams.options().sites().size(), "only the assigned Alias List exposes this site");
            Channel reassigned=manager.getChannelModel().getChannels().getFirst().copyOfPreservingIdentity();
            reassigned.setAliasListDefinition(manager.getAliasModel().getAliasListDefinition(otherList));
            manager.commitAndPublishChannelConfiguration(new ChannelConfigurationSnapshot(List.of(reassigned)),Set.of(reassigned.getConfigurationId()),false);
            assertEquals(baseline,streams.get(id).editRevision());
            assertThrows(IllegalArgumentException.class,()->streams.save(id,"BROADCASTIFY_CALL_SITE",Map.of("enabled",true),baseline));
            assertFalse(streams.get(id).status().enabled());
            streams.save(id,"BROADCASTIFY_CALL_SITE",Map.of("name","Review site selection"),baseline);
            assertFalse(streams.get(id).status().enabled());
        }
        finally { manager.flushConfiguration();MyEventBus.getGlobalEventBus().unregister(manager.getChannelProcessingManager()); }
    }

    @Test void assignmentChecksTrackOnlyDestinationRoutingAndValidateFreshAliases() throws Exception
    {
        Path root=temporary.resolve("scoped-routing");
        SdrTrunkTestDatabase.create(SdrTrunkDatabasePath.getDatabasePath(root));
        ConfigurationManager manager=new ConfigurationManager(new TestPreferences(root),null,new AliasModel(),null);
        try
        {
            manager.init();
            var streams=new StreamingAdministrationService(manager);
            String id=streams.save(null,"BROADCASTIFY_CALL",Map.of("name","Calls"),null).configurationId();
            String other=streams.save(null,"BROADCASTIFY_CALL",Map.of("name","Archive"),null).configurationId();
            AliasAdministrationService aliases=AliasAdministrationServiceTestSupport.create(manager);
            long listId=aliases.createAliasList("County",AliasListFamily.P25).aliasListId();
            Alias first=new Alias("Dispatch");
            first.setAliasListDefinition(manager.getAliasModel().aliasListDefinitions().stream().filter(list->list.getId()==listId).findFirst().orElseThrow());
            first.setMatchIdentifier(new Talkgroup(Protocol.APCO25,101));
            long aliasId=aliases.createAlias(first).aliasIds().getFirst();
            String assignmentBaseline=streams.aliases(id,"",false,0,50).revision();
            streams.assign(other,List.of(aliasId),List.of(),streams.aliases(other,"",false,0,50).revision());
            AliasAdministrationService.AliasEntry opened=aliases.getAlias(aliasId);
            Alias renamed=opened.alias(); renamed.setName("Renamed dispatch");
            aliases.replaceAlias(aliasId,renamed,opened.editRevision());
            streams.save(id,"BROADCASTIFY_CALL",Map.of("name","County calls"),streams.get(id).editRevision());
            assertEquals(assignmentBaseline,streams.aliases(id,"",false,0,50).revision());
            streams.assign(id,List.of(aliasId),List.of(),assignmentBaseline);
            assertTrue(streams.aliases(id,"",true,0,50).items().getFirst().assigned());
            assertTrue(streams.aliases(other,"",true,0,50).items().getFirst().assigned(), "assignment changes preserve other destinations");
            assertThrows(StreamingAdministrationService.StaleRevisionException.class,()->
                streams.assign(id,List.of(),List.of(aliasId),assignmentBaseline));
            String current=streams.aliases(id,"",false,0,50).revision();
            assertThrows(IllegalArgumentException.class,()->streams.assign(id,List.of(Long.MAX_VALUE),List.of(),current));
            assertEquals(current,streams.aliases(id,"",false,0,50).revision(), "failed saves preserve routing");
        }
        finally { manager.flushConfiguration();MyEventBus.getGlobalEventBus().unregister(manager.getChannelProcessingManager()); }
    }

    @Test void reflectorAliasPublicationRequiresAnExplicitPerDestinationChoice() throws Exception
    {
        Path root = temporary.resolve("reflector-publication");
        SdrTrunkTestDatabase.create(SdrTrunkDatabasePath.getDatabasePath(root));
        String provider = "P25_REFLECTOR";
        String id;
        try(var manager = new ConfigurationManager(new TestPreferences(root), null, new AliasModel(), null);
            var model = manager.getBroadcastModel())
        {
            manager.init();
            var service = manager.getStreamingAdministrationService();
            assertEquals(false, service.template(provider).settings().get("publish_aliases"));
            var created = service.save(null, provider, Map.of("name", "County"), null);
            id = created.configurationId();
            assertFalse(((P25ReflectorConfiguration)model.getBroadcastConfiguration(id)).isPublishAliases());
            var saved = service.save(id, provider, Map.of("publish_aliases", true), created.editRevision());
            assertNotEquals(created.editRevision(), saved.editRevision());
            assertThrows(StreamingAdministrationService.StaleRevisionException.class, () ->
                service.save(id, provider, Map.of("publish_aliases", false), created.editRevision()));
            service.save(id, provider, Map.of("name", "Metro"), saved.editRevision());
            var copy = (P25ReflectorConfiguration)model.getBroadcastConfiguration(id).copyOf();
            assertTrue(copy.isPublishAliases());
            assertNotEquals(id, copy.getConfigurationId());
            assertFalse(copy.isEnabled());
            assertEquals(false, service.template(provider).settings().get("publish_aliases"));
        }
        try(var manager = new ConfigurationManager(new TestPreferences(root), null, new AliasModel(), null);
            var model = manager.getBroadcastModel())
        {
            manager.init();
            var service = manager.getStreamingAdministrationService();
            var entry = service.get(id);
            assertEquals(true, entry.destination().settings().get("publish_aliases"));
            service.save(id, provider, Map.of("publish_aliases", false), entry.editRevision());
            assertFalse(((P25ReflectorConfiguration)model.getBroadcastConfiguration(id)).isPublishAliases());
        }
        try(var manager = new ConfigurationManager(new TestPreferences(root), null, new AliasModel(), null);
            var model = manager.getBroadcastModel())
        {
            manager.init();
            assertFalse(((P25ReflectorConfiguration)model.getBroadcastConfiguration(id)).isPublishAliases());
        }
    }

    @Test void reflectorDefaultsReservePortsAcrossEditsAndRestarts() throws Exception
    {
        Path root = temporary.resolve("reflector-ports");
        SdrTrunkTestDatabase.create(SdrTrunkDatabasePath.getDatabasePath(root));
        String provider = "P25_REFLECTOR";
        String second;
        try(var manager = new ConfigurationManager(new TestPreferences(root), null, new AliasModel(), null);
            var model = manager.getBroadcastModel())
        {
            manager.init();
            var service = manager.getStreamingAdministrationService();
            var fields = service.options().providers().stream().filter(p -> p.id().equals(provider)).findFirst().orElseThrow().fields();
            assertEquals(List.of("port", "first_udp_port", "last_udp_port"),
                fields.stream().filter(StreamingConfigurationCodec.Field::advanced).map(StreamingConfigurationCodec.Field::key).toList());
            assertPorts(service.template(provider), 40999, 41000, 41999);
            var first = service.save(null, provider, Map.of("name", "County"), null);
            assertPorts(service.template(provider), 40998, 42000, 42999);
            second = service.save(null, provider, Map.of("name", "Transit"), null).configurationId();
            assertPorts(service.get(second).destination(), 40998, 42000, 42999);
            service.save(second, provider, Map.of("name", "Metro"), service.get(second).editRevision());
            assertPorts(service.template(provider), 40997, 43000, 43999);

            var message = assertThrows(IllegalArgumentException.class, () ->
                service.save(null, provider, Map.of("name", "Fire", "port", 40999), null)).getMessage();
            assertTrue(message.contains("County") && message.contains("40999"));
            var overlap = assertThrows(IllegalArgumentException.class, () ->
                service.save(second, provider, Map.of("first_udp_port", 41999), service.get(second).editRevision()));
            assertTrue(overlap.getMessage().contains("County") && overlap.getMessage().contains("UDP"));
            service.delete(first.configurationId(), first.editRevision());
            assertPorts(service.template(provider), 40999, 41000, 41999);
            var custom = service.save(null, provider, Map.of("name", "Fire", "port", 39000,
                "first_udp_port", 40900, "last_udp_port", 41000), null);
            assertPorts(service.get(custom.configurationId()).destination(), 39000, 40900, 41000);
            assertPorts(service.template(provider), 40999, 43000, 43999);
        }
        try(var manager = new ConfigurationManager(new TestPreferences(root), null, new AliasModel(), null);
            var model = manager.getBroadcastModel())
        {
            manager.init();
            var service = manager.getStreamingAdministrationService();
            assertPorts(service.get(second).destination(), 40998, 42000, 42999);
            assertPorts(service.template(provider), 40999, 43000, 43999);
        }
    }

    @Test void failedSecondReflectorOffersOnlyTheConflictingPortForRepair() throws Exception
    {
        Path root = temporary.resolve("duplicate-reflector");
        SdrTrunkTestDatabase.create(SdrTrunkDatabasePath.getDatabasePath(root));
        try(var manager = new ConfigurationManager(new TestPreferences(root), null, new AliasModel(), null);
            var model = manager.getBroadcastModel())
        {
            manager.init();
            var service = manager.getStreamingAdministrationService();
            String first = service.save(null, "P25_REFLECTOR", Map.of("name", "County"), null).configurationId();
            String second = service.save(null, "P25_REFLECTOR", Map.of("name", "Transit"), null).configurationId();
            // Reproduce a previously saved duplicate directory port without opening a socket.
            var previous = model.getBroadcastConfiguration(second);
            previous.setPort(40999);
            previous.setEnabled(true);
            attachCounterFixture(manager, second, 0);
            model.getConfiguredBroadcasts().getLast().getAudioBroadcaster().setBroadcastState(BroadcastState.ERROR);
            var entry = service.get(second);
            assertPorts(entry.destination(), 40999, 42000, 42999);
            assertNull(service.get(first).portConflict());
            var suggestion = entry.portConflict();
            assertTrue(suggestion.message().contains("County"));
            assertEquals(40998, suggestion.port());
            assertEquals(42000, suggestion.firstUdpPort());
            assertEquals(42999, suggestion.lastUdpPort());
            service.save(second, "P25_REFLECTOR", Map.of("enabled", false, "port", suggestion.port()), entry.editRevision());
            assertPorts(service.get(second).destination(), 40998, 42000, 42999);
            assertPorts(service.get(first).destination(), 40999, 41000, 41999);
        }
    }

    private static void assertPorts(StreamingConfigurationCodec.Definition definition, int directory, int first, int last)
    {
        assertEquals(directory, definition.settings().get("port"));
        assertEquals(first, definition.settings().get("first_udp_port"));
        assertEquals(last, definition.settings().get("last_udp_port"));
    }

    @Test void reflectorPortsFollowTheSameAliasesAcrossEditorsAndRestarts() throws Exception
    {
        Path root = temporary.resolve("reflector");
        Path database = SdrTrunkDatabasePath.getDatabasePath(root);
        SdrTrunkTestDatabase.create(database);
        try(var manager = new ConfigurationManager(new TestPreferences(root), null, new AliasModel(), null))
        {
            manager.init();
            var aliases = AliasAdministrationServiceTestSupport.create(manager);
            long listId = aliases.createAliasList("County", AliasListFamily.P25).aliasListId();
            long other = aliases.createAliasList("Other system", AliasListFamily.P25).aliasListId();
            var list = manager.getAliasModel().getAliasListDefinition(listId);
            var streams = manager.getStreamingAdministrationService();
            var channel = new Channel("Hill");
            channel.setAliasListDefinition(list);
            channel.setDecodeConfiguration(new DecodeConfigP25Phase1());
            var tuner = new SourceConfigTuner();
            tuner.setFrequency(851_000_000L);
            channel.setSourceConfiguration(tuner);
            manager.commitAndPublishChannelConfiguration(new ChannelConfigurationSnapshot(List.of(channel)),
                Set.of(channel.getConfigurationId()), false);
            assertTrue(streams.options().sites().getFirst().p25());
            String id = streams.save(null, "P25_REFLECTOR", Map.of("name","Private", "alias_list_id", listId,
                "channel_configuration_id", channel.getConfigurationId(), "first_udp_port", 40100,
                "last_udp_port", 40101), null).configurationId();
            Alias dispatch = new Alias("Dispatch");
            dispatch.setAliasListDefinition(list);
            dispatch.setMatchIdentifier(new Talkgroup(Protocol.APCO25, 101));
            long first = aliases.createAlias(dispatch).aliasIds().getFirst();
            Alias collision = new Alias("Other Dispatch");
            collision.setAliasListDefinition(manager.getAliasModel().getAliasListDefinition(other));
            collision.setMatchIdentifier(new Talkgroup(Protocol.APCO25, 101));
            long wrong = aliases.createAlias(collision).aliasIds().getFirst();
            Alias range = new Alias("Range");
            range.setAliasListDefinition(list);
            range.setMatchIdentifier(new TalkgroupRange(Protocol.APCO25, 200, 299));
            long rangeId = aliases.createAlias(range).aliasIds().getFirst();
            var page = streams.aliases(id, "", false, 0, 50);
            assertEquals(1, page.total());
            assertThrows(IllegalArgumentException.class, () ->
                streams.assign(id, List.of(wrong), List.of(), page.revision()));
            assertThrows(IllegalArgumentException.class, () ->
                streams.assign(id, List.of(rangeId), List.of(), page.revision()));
            var assigned = streams.assign(id, List.of(first), List.of(), page.revision());
            assertTrue(aliases.getAlias(first).alias().hasBroadcastConfiguration(id));
            streams.assign(id, List.of(), List.of(first), assigned.revision());
            Alias second = new Alias("Works");
            second.setAliasListDefinition(list);
            second.setMatchIdentifier(new Talkgroup(Protocol.APCO25, 102));
            second.addBroadcastChannel(new BroadcastChannel(id, "Private"));
            aliases.createAlias(second, List.of());
            var stored = (P25ReflectorConfiguration)new ConfigurationDatabaseStore(database)
                .load().broadcastConfigurations().getFirst();
            assertEquals(Map.of(101, 40100, 102, 40101), stored.getReservations());
            assertEquals(Set.of(102), stored.routes(manager.getAliasModel().getAliases()).keySet());
            assertEquals(1, streams.aliases(id, "", true, 0, 50).total());
            var entry = aliases.getAlias(first);
            entry.alias().setMatchIdentifier(new Talkgroup(Protocol.APCO25, 103));
            entry.alias().addBroadcastChannel(new BroadcastChannel(id, "Private"));
            assertThrows(IllegalArgumentException.class, () ->
                aliases.replaceAlias(first, entry.alias(), entry.editRevision()));
            assertFalse(aliases.getAlias(first).alias().hasBroadcastConfiguration(id));
            streams.assign(id, List.of(first), List.of(), streams.aliases(id, "", false, 0, 50).revision());
            manager.getBroadcastModel().close();
        }
        try(var manager = new ConfigurationManager(new TestPreferences(root), null, new AliasModel(), null))
        {
            manager.init();
            var config = (P25ReflectorConfiguration)manager.getBroadcastModel().getBroadcastConfigurations().getFirst();
            var routes = config.routes(manager.getAliasModel().getAliases());
            assertEquals(40100, routes.get(101).port());
            assertEquals(40101, routes.get(102).port());

            // Start the saved destination on local ephemeral ports and edit it while it is running.
            var service = manager.getStreamingAdministrationService();
            String id = config.getConfigurationId();
            var selected = service.aliases(id, "", true, 0, 50);
            service.assign(id, List.of(), List.of(selected.items().getLast().id()), selected.revision());
            int http, udp;
            var local = java.net.InetAddress.getByName("127.0.0.1");
            try(var tcp = new java.net.ServerSocket(0, 1, local); var socket = new java.net.DatagramSocket(0, local))
            {
                http = tcp.getLocalPort();
                udp = socket.getLocalPort();
            }
            try(var model = manager.getBroadcastModel())
            {
                service.save(id, "P25_REFLECTOR", Map.of("enabled", true, "port", http,
                    "first_udp_port", udp, "last_udp_port", udp), service.get(id).editRevision());
                assertTrue(model.hasReflectors());
                var live = service.get(id).status();
                for(int i = 0; i < 100 && !live.state().equals("CONNECTED"); i++)
                {
                    Thread.sleep(20);
                    live = service.get(id).status();
                }
                assertEquals("CONNECTED", live.state());
                assertEquals(http, live.reflector().directoryPort());
                assertEquals(udp, live.reflector().talkgroups().getFirst().port());
                var remaining = service.aliases(id, "", true, 0, 50);
                service.assign(id, List.of(), List.of(remaining.items().getFirst().id()), remaining.revision());
                assertFalse(model.hasReflectors());
                for(int i = 0; i < 100 && !service.get(id).status().reflector().talkgroups().isEmpty(); i++)
                    Thread.sleep(20);
                assertTrue(service.get(id).status().reflector().talkgroups().isEmpty());
            }
        }
    }

    @Test void everyProviderRoundTripsThroughTheExistingDatabase() throws Exception
    {
        Path root=temporary.resolve("all-providers");
        Path database=SdrTrunkDatabasePath.getDatabasePath(root);
        SdrTrunkTestDatabase.create(database);
        ConfigurationManager manager=new ConfigurationManager(new TestPreferences(root),null,new AliasModel(),null);
        try
        {
            manager.init();
            var service=new StreamingAdministrationService(manager);
            for(var provider: StreamingConfigurationCodec.providers())
            {
                assertTrue(service.template(provider.id()).configuredCredentials().isEmpty());
                boolean reflector=provider.id().equals("P25_REFLECTOR");
                String secret=reflector ? null : provider.fields().stream().filter(field -> field.type().equals("password")).findFirst().orElseThrow().key();
                var saved=service.save(null,provider.id(),reflector ? Map.of("name",provider.label()) :
                    Map.of("name",provider.label(),secret,"fixture-only-secret"),null);
                var stored=new ConfigurationDatabaseStore(database).load().broadcastConfigurations().stream()
                    .filter(item -> item.getConfigurationId().equals(saved.configurationId())).findFirst().orElseThrow();
                assertEquals(provider.id(),stored.getBroadcastServerType().name());
                assertEquals(reflector ? Set.of() : Set.of(secret),StreamingConfigurationCodec.view(stored).configuredCredentials());
                assertFalse(service.get(saved.configurationId()).toString().contains("fixture-only-secret"));
            }
            assertEquals(10,new ConfigurationDatabaseStore(database).load().broadcastConfigurations().size());
            var site=service.catalog().destinations().stream().filter(item -> item.provider().equals("BROADCASTIFY_CALL_SITE")).findFirst().orElseThrow();
            assertThrows(IllegalArgumentException.class,() -> service.save(site.configurationId(),site.provider(),
                Map.of("enabled",true,"system_id",42,"alias_list_id",999L,"channel_configuration_id",UUID.randomUUID().toString()),service.get(site.configurationId()).editRevision()));
            assertFalse(service.get(site.configurationId()).status().enabled());
        }
        finally { manager.flushConfiguration();MyEventBus.getGlobalEventBus().unregister(manager.getChannelProcessingManager()); }
    }

    @Test void duplicateRejectionsAreSessionCountersOnlyForBroadcastifyCallsSenders() throws Exception
    {
        Path root=temporary.resolve("duplicate-rejection-status");
        SdrTrunkTestDatabase.create(SdrTrunkDatabasePath.getDatabasePath(root));
        ConfigurationManager manager=new ConfigurationManager(new TestPreferences(root),null,new AliasModel(),null);
        try
        {
            manager.init();
            var service=new StreamingAdministrationService(manager);
            String calls=service.save(null,"BROADCASTIFY_CALL",Map.of("name","Calls"),null).configurationId();
            String site=service.save(null,"BROADCASTIFY_CALL_SITE",Map.of("name","Site calls"),null).configurationId();
            String icecast=service.save(null,"ICECAST_HTTP",Map.of("name","Icecast"),null).configurationId();
            String inactive=service.save(null,"BROADCASTIFY_CALL",Map.of("name","Inactive calls"),null).configurationId();
            attachCounterFixture(manager,calls,7);
            attachCounterFixture(manager,site,11);
            attachCounterFixture(manager,icecast,19);

            assertEquals(7,service.get(calls).status().duplicateRejected());
            assertEquals(11,service.get(site).status().duplicateRejected());
            assertNull(service.get(icecast).status().duplicateRejected(), "Other providers do not implement this outcome");
            assertNull(service.get(inactive).status().duplicateRejected(), "A missing sender has no session counter");
            for(String id: List.of(calls,site,icecast))
            {
                var status=service.get(id).status();
                assertEquals(4,status.queued());
                assertEquals(5,status.sent());
                assertEquals(2,status.agedOff());
                assertEquals(3,status.errors());
            }
            var catalog=service.catalog().destinations().stream()
                .collect(java.util.stream.Collectors.toMap(StreamingAdministrationService.Status::configurationId,item->item));
            assertEquals(7,catalog.get(calls).duplicateRejected());
            assertEquals(11,catalog.get(site).duplicateRejected());
            assertNull(catalog.get(icecast).duplicateRejected());
            assertNull(catalog.get(inactive).duplicateRejected());

            attachCounterFixture(manager,calls,0);
            assertEquals(0,service.get(calls).status().duplicateRejected(), "A replacement sender starts a new session");
        }
        finally { manager.flushConfiguration();MyEventBus.getGlobalEventBus().unregister(manager.getChannelProcessingManager()); }
    }

    static void attachCounterFixture(ConfigurationManager manager, String id, int duplicates)
    {
        ConfiguredBroadcast configured=manager.getBroadcastModel().getConfiguredBroadcasts().stream()
            .filter(item->item.getBroadcastConfiguration().getConfigurationId().equals(id)).findFirst().orElseThrow();
        configured.setAudioBroadcaster(new AbstractAudioBroadcaster<BroadcastConfiguration>(configured.getBroadcastConfiguration())
        {
            { mStreamedAudioCount=5; mAgedOffAudioCount=2; mErrorAudioCount=3; }
            @Override public void start() {}
            @Override public void stop() {}
            @Override public void dispose() {}
            @Override public void receive(AudioRecording recording) {}
            @Override public int getAudioQueueSize() { return 4; }
            @Override public int getDuplicateRejectedAudioCount() { return duplicates; }
        });
    }

    static final class TestPreferences extends UserPreferences
    {
        private final DirectoryPreference directories;
        TestPreferences(Path root) { directories=new DirectoryPreference(type -> {}) {
            @Override public Path getDirectoryApplicationRoot() { return root; }
        }; }
        @Override public DirectoryPreference getDirectoryPreference() { return directories; }
    }
}
