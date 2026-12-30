package com.kongye.keyboard;

import android.app.Activity;
import android.app.DownloadManager;
import android.app.Instrumentation;
import android.content.Context;
import android.database.Cursor;
import android.os.Bundle;
import com.google.android.gms.tasks.Task;
import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.common.model.RemoteModelManager;
import com.google.mlkit.nl.translate.TranslateRemoteModel;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.Translator;
import com.google.mlkit.nl.translate.TranslatorOptions;
import com.k2fsa.sherpa.onnx.WaveData;
import com.k2fsa.sherpa.onnx.WaveReader;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import kotlin.Unit;

/** Release 设备验证；voice-start 短暂开麦检查启动时间，其他模式使用公开样本或独立输入框。 */
public final class OfflineResourcesCheck extends Instrumentation {
    private String mode = "all";
    private String corpusSplit = "validation";
    private String corpusRunToken = "";
    private boolean phoneUiAuthorized = false;
    private String checkpointToken = "";
    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        if (args != null) checkpointToken = args.getString("checkpointToken", "");
        if (args != null) { mode = args.getString("mode", "all"); corpusSplit = args.getString("split", "validation"); corpusRunToken = args.getString("runToken", ""); phoneUiAuthorized = "true".equals(args.getString("phoneUiAuthorized", "false")); }
        start();
    }
    private void report(String message) {
        Bundle bundle = new Bundle(); bundle.putString("stream", message + "\n"); sendStatus(0, bundle);
    }
    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
    private static <T> T await(Task<T> task, int seconds) throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        task.addOnCompleteListener(Runnable::run, complete -> latch.countDown());
        require(latch.await(seconds, TimeUnit.SECONDS), "Task timed out");
        if (!task.isSuccessful()) throw new Exception("Task failed", task.getException());
        return task.getResult();
    }
    @Override public void onStart() {
        JSONObject result = new JSONObject();
        try {
            if(mode.startsWith("phone-checkpoint-")){DeviceStateCheckpoint.run(this,corpusRunToken,mode.substring("phone-checkpoint-".length()),phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if(mode.startsWith("personal-provenance-")){PersonalProvenanceRegression.INSTANCE.run(this,corpusRunToken,mode);finish(Activity.RESULT_OK,new Bundle());return;}
            Context ctx = getTargetContext();
            if ("floating-viewport".equals(mode)) {
                require(!phoneUiAuthorized, "Emulator only");
                FloatingViewportRegression.INSTANCE.run(this, corpusRunToken);
                finish(Activity.RESULT_OK, new Bundle());return;
            }
            if ("first-restore".equals(mode) || "primary-prefix".equals(mode) ||
                    "initial-burst".equals(mode) || "initial-pairs".equals(mode) || "initial-order".equals(mode)) {
                FirstRestoreProbe.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized,checkpointToken,mode);
                finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("intent-engine".equals(mode)) {IntentEngineProbe.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized,checkpointToken);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("number-symbols-ui".equals(mode)) {FastSpellingUiRegression.INSTANCE.runNumberSymbols(this,corpusRunToken);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("number-symbols".equals(mode)) {NumberSymbolRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("syllable-first-ui".equals(mode)) {FastSpellingUiRegression.INSTANCE.runSyllableFirst(this,corpusRunToken);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("daily-phrases-ui".equals(mode)) {FastSpellingUiRegression.INSTANCE.runDailyPhrases(this,corpusRunToken);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("phrase-coverage-ui".equals(mode)) {FastSpellingUiRegression.INSTANCE.runPhraseCoverage(this,corpusRunToken);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("short-exact-ui".equals(mode)) {FastSpellingUiRegression.INSTANCE.runShortExact(this,corpusRunToken);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("syllable-first".equals(mode)||"syllable-probe".equals(mode)) {SyllableFirstRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized,"syllable-probe".equals(mode));finish(Activity.RESULT_OK,new Bundle());return;}
            if ("daily-phrases".equals(mode)||"daily-phrases-probe".equals(mode)) {DailyPhraseProbe.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized,"daily-phrases-probe".equals(mode));finish(Activity.RESULT_OK,new Bundle());return;}
            if ("phrase-coverage".equals(mode)||"phrase-coverage-probe".equals(mode)) {PhraseCoverageProbe.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized,"phrase-coverage-probe".equals(mode));finish(Activity.RESULT_OK,new Bundle());return;}
            if ("short-exact".equals(mode)||"short-exact-probe".equals(mode)) {ShortExactProbe.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized,"short-exact-probe".equals(mode));finish(Activity.RESULT_OK,new Bundle());return;}
            if ("composition-restart".equals(mode)) {RestartCompositionRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("composition-lifecycle".equals(mode)) {CompositionLifecycleProbe.INSTANCE.run(this,corpusRunToken);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("composition-boundaries".equals(mode)) {CompositionBoundaryRegression.INSTANCE.run(this,corpusRunToken);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("fast-sequence".equals(mode)) {FastSequenceRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("fast-spelling-ui".equals(mode)) {FastSpellingUiRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("fast-spelling-probe".equals(mode)) {FastSpellingProbe.INSTANCE.run(this,corpusRunToken);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("slip-coverage-probe".equals(mode)) {SlipCoverageProbe.INSTANCE.run(this,corpusRunToken);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("compound-slip-probe".equals(mode)) {CompoundSlipProbe.INSTANCE.run(this,corpusRunToken);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("phonetic-prefix".equals(mode)) {PhoneticPrefixRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("pinyin-live-400".equals(mode)) {LiveInteraction240Regression.INSTANCE.run(this,true);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("learning-400".equals(mode)) {FcitxRegression.INSTANCE.learning(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("lexicon-daily".equals(mode)) {LexiconDailyRegression.INSTANCE.run(this,corpusRunToken);finish(Activity.RESULT_OK,new Bundle());return;}
            if (mode.startsWith("phrase-learning-")) {PhraseLearningRegression.INSTANCE.run(this,mode.substring(16));finish(Activity.RESULT_OK,new Bundle());return;}
            if ("layout-400".equals(mode)) {Layout400Regression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("floating-edit".equals(mode)) {FloatingEditRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("pinyin-400".equals(mode)) {Pinyin400Regression.INSTANCE.run(this);report("PINYIN 4.0 COVERAGE PASSED");finish(Activity.RESULT_OK,new Bundle());return;}
            if ("umlaut-display".equals(mode)) {UmlautDisplayRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("resource-policy".equals(mode)) {ResourcePolicyRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("review306".equals(mode)) {Review306Regression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("update-install".equals(mode)) {UpdateRegression.testInstallation(this);report("INSTALLATION SESSION, PROGRESS AND CANCELLATION PASSED");finish(Activity.RESULT_OK,new Bundle());return;}
            if ("handwriting-components".equals(mode)) {HandwritingComponentRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("rare-handwriting".equals(mode)) {
                require(!phoneUiAuthorized, "Emulator only");
                RareHandwritingRegression.INSTANCE.run(this, corpusRunToken);
                finish(Activity.RESULT_OK, new Bundle());return;
            }
            if ("handwriting-touch".equals(mode)) {HandwritingTouchRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("handwriting-punctuation".equals(mode)) {HandwritingPunctuationRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("handwriting-symbols".equals(mode)) {HandwritingSymbolsRegression.INSTANCE.run(this,corpusRunToken);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("touch-recognition".equals(mode)) {TouchRecognitionRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("touch-shadow".equals(mode)) {TouchShadowProbe.INSTANCE.run(this,corpusRunToken);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("touch-pairs".equals(mode)||"touch-pairs-check".equals(mode)||"touch-intents".equals(mode)) {
                require(!phoneUiAuthorized,"Dedicated emulator only");
                TouchImeProbe.INSTANCE.runPairs(this,corpusRunToken,mode);
                finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("touch-ime".equals(mode)) {
                require(!phoneUiAuthorized,"Dedicated emulator only");
                TouchImeProbe.INSTANCE.run(this,corpusRunToken);
                finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("sms-source".equals(mode) || "sms-source-locked".equals(mode) || "sms-resume-guards".equals(mode)) {SmsSourceRegression.INSTANCE.run(this,corpusRunToken,mode);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("sms-freshness".equals(mode)) {SmsFreshnessRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("sms-priority".equals(mode)) {SmsPriorityRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("fast-typing".equals(mode)) {FastTypingRegression.INSTANCE.run(this,corpusRunToken);finish(Activity.RESULT_OK,new Bundle());return;}
            if (mode.startsWith("flow-")) {
                require(!phoneUiAuthorized && android.os.Build.MODEL.startsWith("sdk_") &&
                        "ranchu".equals(android.os.Build.HARDWARE),"Dedicated emulator only");
                FlowProbe.INSTANCE.run(this,corpusRunToken,mode);
                report("FLOW PROBE PASSED "+mode);
                finish(Activity.RESULT_OK,new Bundle());return;
            }
            if (mode.startsWith("lex-")) {
                require(!phoneUiAuthorized && android.os.Build.MODEL.startsWith("sdk_") &&
                        "ranchu".equals(android.os.Build.HARDWARE),"Dedicated emulator only");
                if ("lex-verify".equals(mode) || mode.matches("lex-(table|bytes)-(sj|yw|fan|github|memory)") ||
                        "lex-shared-verify".equals(mode) || mode.matches("lex-shared-(table|index)-(sj|yw|fan|github|git|helo|memory)")) {
                    ExactLookupProbe.INSTANCE.run(this,corpusRunToken,mode);
                    report("LEX LOOKUP PASSED "+mode);
                } else if ("lex-guards".equals(mode)) {
                    FastSpellingUiRegression.INSTANCE.runLexGuards(this,corpusRunToken);
                } else {
                    require(mode.matches("lex-(control|sample)-(sj|yw)-(on|off)"),"Unknown English profile");
                    int profile=mode.startsWith("lex-sample-") ? 6 : 5;
                    FastTypingRegression.INSTANCE.run(this,corpusRunToken,true,false,false,true,true,false,false,true,true,false,false,profile,mode);
                    report("LEX WINDOW PASSED "+mode);
                }
                finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("layer-record".equals(mode) || "warm-repeat".equals(mode) || "warm-neutral".equals(mode) ||
                    "warm-complete".equals(mode) || "apply-sample".equals(mode) || "apply-control".equals(mode)) {
                require(!phoneUiAuthorized,"Emulator only");
                int profile = "apply-sample".equals(mode) ? 6 : "apply-control".equals(mode) ? 5 :
                        "layer-record".equals(mode) ? 4 : "warm-complete".equals(mode) ? 3 : "warm-neutral".equals(mode) ? 2 : 1;
                FastTypingRegression.INSTANCE.run(this,corpusRunToken,true,false,false,true,true,false,false,true,true,false,false,profile);
                finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("live-frame-sample".equals(mode)) {
                require(!phoneUiAuthorized,"Emulator only");
                FastTypingRegression.INSTANCE.run(this,corpusRunToken,true,false,false,true,true,false,false,true,true,false,true);
                finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("live-frame-reverse".equals(mode)) {
                require(!phoneUiAuthorized,"Emulator only");
                FastTypingRegression.INSTANCE.run(this,corpusRunToken,true,false,false,true,true,false,false,true,true,true);
                finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("live-frame".equals(mode)) {
                require(!phoneUiAuthorized,"Emulator only");
                FastTypingRegression.INSTANCE.run(this,corpusRunToken,true,false,false,true,true,false,false,true,true);
                finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("live-backlog".equals(mode)) {
                require(!phoneUiAuthorized,"Emulator only");
                FastTypingRegression.INSTANCE.run(this,corpusRunToken,true,false,false,true,true,false,false,true);
                finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("tap-prefix".equals(mode)) {FastTypingRegression.INSTANCE.run(this,corpusRunToken,true,false,false,true,true,true,true);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("tap-refresh".equals(mode)) {FastTypingRegression.INSTANCE.run(this,corpusRunToken,true,false,false,true,true,true);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("repair-response".equals(mode)) {FastTypingRegression.INSTANCE.run(this,corpusRunToken,true,false,false,true,true);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("keyboard-response".equals(mode)) {FastTypingRegression.INSTANCE.run(this,corpusRunToken,true,false,false,true);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("fast-typing-warm".equals(mode)) {FastTypingRegression.INSTANCE.run(this,corpusRunToken,true);finish(Activity.RESULT_OK,new Bundle());return;}
            if (mode.startsWith("phone-fast-typing-warm-homophones-")) {
                require(phoneUiAuthorized,"Phone UI test not authorized");
                RepairHomophoneRegression.INSTANCE.warmControl(this,corpusRunToken,!mode.contains("-off-"),true,mode.contains("-short-"));finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("phone-fast-typing".equals(mode) || "phone-fast-typing-warm".equals(mode)) {
                require(phoneUiAuthorized,"Phone UI test not authorized");
                FastTypingRegression.INSTANCE.run(this,corpusRunToken,mode.endsWith("warm"),true);finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("phone-smoke".equals(mode)) {PhoneSmokeRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("phone-smoke-landscape".equals(mode)) {PhoneSmokeRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized,true);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("phone-edit".equals(mode)) {PhoneSmokeRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized,false,true);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("phone-edit-landscape".equals(mode)) {PhoneSmokeRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized,true,true);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("keyboard-panels".equals(mode)) {KeyboardPanelRegression.INSTANCE.run(this,corpusRunToken);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("home-search-back".equals(mode)) {HomeSearchBackRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("settings-navigation".equals(mode)) {SettingsNavigationRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("input-coverage".equals(mode)) {InputCoverageRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("punctuation-flicks".equals(mode)) {PunctuationFlickRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("settings-restored-controls".equals(mode)) {SettingsOrganizationRegression.INSTANCE.run(this,true);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("settings-organization".equals(mode)) {SettingsOrganizationRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("layout-backup-ui".equals(mode)) {SettingsLayoutBackupRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}

            if ("split-gap".equals(mode)) {SplitGapRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("orientation-keyboard".equals(mode)) {OrientationKeyboardRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("floating-layout-400".equals(mode)) {FloatingLayout400Regression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("floating-layout-live-400".equals(mode)) {FloatingLayout400Regression.INSTANCE.live(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("floating-mode".equals(mode)) {FloatingModeRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("factory-reset".equals(mode)) {FactoryResetRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("factory-defaults".equals(mode)) {FactoryDefaultsRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("capture-sony-defaults".equals(mode)) {DefaultProfileCapture.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("nov17-flick-defaults".equals(mode)) {FlickDefaultsNov17Regression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("nov17-pictures".equals(mode)) {SettingsNov17Pictures.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("setting-dependencies".equals(mode)) {SettingsDependencyRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("adjustment-readability".equals(mode)) {AdjustmentReadabilityRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("backup-frequency".equals(mode)) {BackupFrequencyRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("webdav-backup".equals(mode)) {WebDavBackupRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("settings-numeric-order".equals(mode)) {SettingsNoticeRegression.INSTANCE.run(this,true);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("settings-notices".equals(mode)) {SettingsNoticeRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("feedback-controls".equals(mode)) {FeedbackControlsRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("correction-live".equals(mode)) {CorrectionLiveRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("fuzzy-switches-no-homophones".equals(mode)) {FuzzySwitchRegression.INSTANCE.withoutRepairHomophones(this,corpusRunToken);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("fuzzy-switches".equals(mode)) {FuzzySwitchRegression.INSTANCE.run(this,corpusRunToken);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("correction-switches".equals(mode)) {CorrectionSwitchRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("engine-startup".equals(mode)) {EngineStartupRegression.INSTANCE.run(this,corpusRunToken);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("candidate-latency".equals(mode)) {CandidateLatencyProbe.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("candidate-strip".equals(mode)) {CandidateStripProbe.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("native-batch-lab".equals(mode)) {NativeBatchLabRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("native-batch-ui-lab".equals(mode)) {NativeBatchLabRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized,true);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("native-batch-matrix-lab".equals(mode)) {NativeBatchLabRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized,true,true);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("bundled-batch".equals(mode)) {BundledBatchRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("english-priority-ui".equals(mode)) {FastSpellingUiRegression.INSTANCE.runEnglishPriority(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("repair-backfill-ui".equals(mode)) {FastSpellingUiRegression.INSTANCE.runBackfill(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("repair-backfill".equals(mode)) {RepairBackfillRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("repair-coverage-probe".equals(mode)) {RepairCoverageProbe.INSTANCE.run(this,corpusRunToken);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("requested-phrases-ui".equals(mode)) {FastSpellingUiRegression.INSTANCE.runRequestedPhrases(this,corpusRunToken);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("requested-phrases-probe".equals(mode)) {RepairCoverageProbe.INSTANCE.run(this,corpusRunToken,false,false,false,true);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("reported-coverage-probe".equals(mode)) {RepairCoverageProbe.INSTANCE.run(this,corpusRunToken,true);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("sentence-coverage-probe".equals(mode)) {RepairCoverageProbe.INSTANCE.run(this,corpusRunToken,false,true,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("candidate-quality-ui".equals(mode)) {FastSpellingUiRegression.INSTANCE.runCandidateQuality(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("candidate-quality-profile".equals(mode)) {CandidateQualityRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized,true);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("complete-sentence-profile".equals(mode)) {CompleteSentenceRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized,true);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("complete-sentence-ui".equals(mode)) {FastSpellingUiRegression.INSTANCE.runCompleteSentence(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("complete-sentence".equals(mode)) {CompleteSentenceRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("retained-compound-ui".equals(mode)) {FastSpellingUiRegression.INSTANCE.runRetainedCompound(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("retained-exact-ui".equals(mode)) {FastSpellingUiRegression.INSTANCE.runRetainedExact(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("umlaut-alias-ui".equals(mode)) {FastSpellingUiRegression.INSTANCE.runUmlautAlias(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("umlaut-alias".equals(mode)) {UmlautCoverageProbe.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized,true);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("umlaut-coverage-probe".equals(mode)) {UmlautCoverageProbe.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized,false);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("retained-exact".equals(mode)) {RetainedExactRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("retained-compound".equals(mode)) {RetainedCompoundRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("retained-compound-probe".equals(mode)) {RetainedCompoundProbe.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("first-batch-probe".equals(mode)) {FastSpellingUiRegression.INSTANCE.runFirstBatchProbe(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("repeated-slip".equals(mode)) {RepeatedSlipRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("repeated-slip-ui".equals(mode)) {FastSpellingUiRegression.INSTANCE.runRepeatedSlip(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("repeated-slip-probe".equals(mode)) {RepeatedSlipProbe.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("colloquial-probe".equals(mode)) {ColloquialProbe.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("candidate-quality".equals(mode)) {CandidateQualityRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("candidate-quality-probe".equals(mode)) {CandidateQualityProbe.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("compound-swap".equals(mode)) {CompoundSwapRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("compound-swap-ui".equals(mode)) {FastSpellingUiRegression.INSTANCE.runCompoundSwap(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("guarded-swap".equals(mode)) {GuardedSwapRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("sentence-swap-ui".equals(mode)) {ReportedSlipUiRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized,false,true);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("verified-swap-priority".equals(mode)) {VerifiedSwapPriorityRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("swap-priority-ui".equals(mode)) {ReportedSlipUiRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized,false,true,true);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("phone-reported-slips-ui".equals(mode)) {FastSpellingUiRegression.INSTANCE.runNewSlips(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("reported-slips-ui".equals(mode)) {ReportedSlipUiRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized,false);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("single-edit-priority".equals(mode)) {SingleEditPriorityRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("floating-spelling-edge".equals(mode)) {ReportedSlipUiRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized,true);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("spelling-generation-probe".equals(mode)) {SpellingGenerationProbe.INSTANCE.run(this,corpusRunToken);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("swap-preview".equals(mode)) {SwapPreviewRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("english-priority".equals(mode)) {EnglishPriorityRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("reported-input".equals(mode)) {ReportedInputRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("fan-candidates".equals(mode)) {FanCandidateProbe.INSTANCE.run(this,corpusRunToken);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("secondary-ranking-probe".equals(mode)) {SecondaryRepairRankingProbe.INSTANCE.run(this,corpusRunToken);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("repair-homophones".equals(mode)) {RepairHomophoneRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("low-frequency-repair".equals(mode)) {LowFrequencyRepairRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("repair-ranking".equals(mode)) {RepairRankingRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("repair-reuse".equals(mode)) {RepairReuseRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("repair-order".equals(mode)) {RepairOrderRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("handwriting-rotation".equals(mode)) {HandwritingRotationRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("handwriting-resize".equals(mode)) {HandwritingResizeRegression.INSTANCE.run(this,corpusRunToken);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("parallel-sentence".equals(mode)) {ParallelSentenceRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("native-prefix".equals(mode)) {NativePrefixRegression.INSTANCE.run(this,corpusRunToken);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("startup-commit".equals(mode)) {StartupCommitRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("startup-readiness".equals(mode) || "startup-fallback".equals(mode)) {StartupReadinessRegression.INSTANCE.run(this,corpusRunToken,"startup-fallback".equals(mode));finish(Activity.RESULT_OK,new Bundle());return;}
            if ("abbreviation-coverage".equals(mode)) {AbbreviationCoverageProbe.INSTANCE.run(this,corpusRunToken);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("abbreviation-selection".equals(mode)) {AbbreviationSelectionRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("correction-matrix".equals(mode)) {CorrectionMatrixRegression.INSTANCE.run(this,corpusRunToken);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("paired-symbols".equals(mode)) {PairedSymbolsRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("clip-suggestion".equals(mode)) {ClipSuggestionRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("backup-resources".equals(mode)) {BackupResourceRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("update-dialog".equals(mode)) {UpdateDialogRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("settings-nov17".equals(mode)) {SettingsNov17Regression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if (mode.startsWith("light-pack-")) {LightResourcesRegression.INSTANCE.pack(this,mode.substring(11));finish(Activity.RESULT_OK,new Bundle());return;}
            if ("settings-preview".equals(mode)) {SettingsPreviewRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("local-grammar".equals(mode)) {LightResourcesRegression.INSTANCE.importLocalGrammar(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("light-grammar".equals(mode)) {LightResourcesRegression.INSTANCE.grammar(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("note-delete".equals(mode)) {NoteDeletionRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("phone-miui-notes".equals(mode)) {MiuiNotesRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("phone-miui-recording".equals(mode)) {MiuiNotesRegression.INSTANCE.run(this,corpusRunToken,phoneUiAuthorized,true);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("light-resources".equals(mode) || "light-download".equals(mode)) {LightResourcesRegression.INSTANCE.run(this,"light-download".equals(mode));finish(Activity.RESULT_OK,new Bundle());return;}
            if ("polish-offline".equals(mode)) {VoicePolishRegression.INSTANCE.run(this,true);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("polish-online".equals(mode)) {VoicePolishRegression.INSTANCE.run(this,false);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("typing-stats".equals(mode)) {TypingStatsRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("stats-report-ui".equals(mode)) {StatsReportUiRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("pinyin-adversarial".equals(mode)) {PinyinAdversarialRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("pinyin41".equals(mode)) {PinyinAdversarialRegression.INSTANCE.corpus(this,corpusSplit,corpusRunToken);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("v3".equals(mode)) {V3Regression.INSTANCE.run(this);report("V3 INPUT AND SETTINGS BEHAVIOR PASSED");finish(Activity.RESULT_OK,new Bundle());return;}
            if ("partial-delete".equals(mode)) {PartialSelectionDeleteRegression.INSTANCE.run(this);report("PARTIAL SELECTION PINYIN RESTORE PASSED");finish(Activity.RESULT_OK,new Bundle());return;}
            if ("candidate-mode".equals(mode)) {CandidateModeRegression.INSTANCE.run(this);report("CANDIDATE WORD/CHARACTER MODE PASSED");finish(Activity.RESULT_OK,new Bundle());return;}
            if ("candidate-pinyin-selection".equals(mode)) {CandidatePinyinSelectionRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("autofill-transition".equals(mode)) {
                AutofillTransitionRegression.INSTANCE.run(this);report("BROWSER AUTOFILL AND FIELD TRANSITIONS PASSED");finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("settings-241".equals(mode)) {SettingsInteraction241Regression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("association-ui".equals(mode)) {AssociationUiRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;}
            if ("live-240".equals(mode)) {
                LiveInteraction240Regression.INSTANCE.run(this);report("ALL 2.4 LIVE BUBBLE / GROUPING / GESTURE CHECKS PASSED");finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("interaction-240".equals(mode)) {
                Interaction240Regression.INSTANCE.run(this);report("ALL 2.4 GROUPING / PREVIEW / MARKDOWN / RECENCY CHECKS PASSED");finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("interaction-230".equals(mode)) {
                Interaction230Regression.INSTANCE.run(this);report("ALL 2.3 CANDIDATE / GESTURE / SMS CHECKS PASSED");finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("fcitx-coexist".equals(mode)) {
                FcitxRegression.INSTANCE.run(this);
                PinyinEngine.INSTANCE.initialize(ctx);
                HandwritingRegression.INSTANCE.run(this);
                StreamingVoiceRegression.INSTANCE.run(this);
                report("ALL FCITX / RIME / HANDWRITING / VOICE COEXISTENCE CHECKS PASSED");finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("fcitx".equals(mode)) {
                FcitxRegression.INSTANCE.run(this);report("ALL OFFICIAL FCITX ENGINE CHECKS PASSED");finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("mixed-tail".equals(mode)) {
                FcitxRegression.INSTANCE.mixedTail(this);finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("sentence-repairs".equals(mode)) {
                FcitxRegression.INSTANCE.sentenceRepairs(this);finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("rime".equals(mode)) {
                RimeRegression.INSTANCE.run(this);report("ALL NATIVE RIME DECODER CHECKS PASSED");finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("open-handwriting".equals(mode)) {
                HandwritingRegression.INSTANCE.run(this);report("ALL OPEN HANDWRITING AND POLYPHONIC TONE CHECKS PASSED");finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("streaming-voice".equals(mode)) {
                StreamingVoiceRegression.INSTANCE.run(this);report("ALL OFFLINE STREAMING VOICE CHECKS PASSED");finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("landscape-editor".equals(mode)) {
                LandscapeEditorRegression.run(this);report("ALL COMPACT LANDSCAPE EDITOR CHECKS PASSED");finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("motion".equals(mode)) {
                MotionRegression.run(this);report("ALL OPAQUE KEYBOARD TRANSITION CHECKS PASSED");finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("settings-motion".equals(mode)) {
                SettingsMotionRegression.INSTANCE.run(this);report("ALL SETTINGS INTRO MOTION CHECKS PASSED");finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("clipboard-performance".equals(mode)) {
                ClipboardPerformanceRegression.INSTANCE.run(this);finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("clipboard-motion".equals(mode)) {
                ClipboardMotionRegression.INSTANCE.run(this);report("ALL EMPTY CLIPBOARD CATEGORY MOTION CHECKS PASSED");finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("app-update-download".equals(mode)) {
                UpdateRegression.download(this);report("ALL LIVE IN-APP APK DOWNLOAD CHECKS PASSED");finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("remote-history".equals(mode)) {
                RemoteHistoryRegression.run(this);report("ALL UU INPUT HISTORY CHECKS PASSED");finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("app-update".equals(mode)) {
                UpdateRegression.run(this);report("ALL IN-APP UPDATE VALIDATION CHECKS PASSED");finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("sink-editor".equals(mode)) {
                SinkEditorRegression.run(this);report("ALL LOCAL CLIPBOARD EDITOR CHECKS PASSED");finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("vault-fixture-on".equals(mode) || "vault-fixture-off".equals(mode)) {
                android.content.SharedPreferences prefs=ctx.getSharedPreferences("kongye",0);
                android.content.SharedPreferences backup=ctx.getSharedPreferences("vault-ui-restore",0);
                if ("vault-fixture-on".equals(mode)) {
                    if(!backup.contains("saved")) backup.edit().putBoolean("saved",true).putBoolean("enabled",prefs.getBoolean("vault_fill",false)).putBoolean("hadSource",prefs.contains("vault_package")).putString("source",prefs.getString("vault_package",null)).commit();
                    prefs.edit().putBoolean("vault_fill",true).putString("vault_package","com.kongye.docs.upgradefixture").commit();
                } else if(backup.contains("saved")) {
                    android.content.SharedPreferences.Editor edit=prefs.edit().putBoolean("vault_fill",backup.getBoolean("enabled",false));
                    if(backup.getBoolean("hadSource",false)) edit.putString("vault_package",backup.getString("source",null)); else edit.remove("vault_package");
                    edit.commit();backup.edit().clear().commit();
                }
                report("FIXTURE CONFIGURATION UPDATED");finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("vault-live".equals(mode)) {
                VaultRegression.live(this);report("ALL CROSS-APP VAULT CONTRACT CHECKS PASSED");finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("vault".equals(mode)) {
                VaultRegression.run(this);report("ALL VAULT PRIVACY AND FLOW REGRESSIONS PASSED");finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("composition".equals(mode)) {
                checkComposition(ctx);
                report("ALL COMPOSITION EDITOR CHECKS PASSED");finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("engine".equals(mode)) {
                long start=android.os.SystemClock.elapsedRealtime();
                Lexicon.INSTANCE.loadFrom(ctx.getAssets().open("lexicon.txt"),null,false);
                report("PASS engine cold load ms: "+(android.os.SystemClock.elapsedRealtime()-start));
                for(String[] sample:new String[][]{{"nain","年"},{"sih","是"},{"zhrmbang","真棒"},{"zhenbng","真棒"},{"zhenbgang","真棒"},{"nihoa","你好"},{"mihao","你好"},{"nhao","你好"},{"nihaoo","你好"}}) {
                    long query=System.nanoTime();
                    java.util.List<Cand> found=Lexicon.INSTANCE.candidates(sample[0],true);
                    require(!found.isEmpty() && found.get(0).getW().equals(sample[1]),"Wrong correction: "+sample[0]);
                    require(found.get(0).getN()==sample[0].length(),"Wrong consumed input length");
                    require(found.get(0).getMask()!=null,"Missing typo highlight");
                    report("PASS "+sample[0]+" → "+sample[1]+" in "+((System.nanoTime()-query)/1000)+" us");
                }
                require(Lexicon.INSTANCE.candidates("u",true).get(0).getW().equals("u"),"Invalid syllable returned Han characters");
                Lexicon.INSTANCE.setFuzzyRules(new java.util.HashSet<>(java.util.Arrays.asList(ctx.getSharedPreferences("kongye",Context.MODE_PRIVATE).getString("fuzzy","").split(","))));
                require(Lexicon.INSTANCE.candidates("nain",true).get(0).getW().equals("年"),"Fuzzy completion displaced transpose correction");
                report("PASS nain → 年 with the phone's fuzzy preferences");
                report("ALL DEVICE ENGINE CHECKS PASSED");
                finish(Activity.RESULT_OK,new Bundle());return;
            }
            if ("voice-start".equals(mode)) {
                checkVoiceStart(ctx);
                report("ALL VOICE STARTUP CHECKS PASSED");
                finish(Activity.RESULT_OK, new Bundle());
                return;
            }
            if ("voice-appearance".equals(mode)) {
                require(!phoneUiAuthorized && "ranchu".equals(android.os.Build.HARDWARE), "Emulator only");
                VoiceAppearanceRegression.INSTANCE.run(this);
                report("VOICE APPEARANCE PASSED");
                finish(Activity.RESULT_OK, new Bundle());
                return;
            }
            if ("voice-ui".equals(mode)) {
                checkVoiceUi(ctx);
                report("ALL VOICE UI REGRESSIONS PASSED");
                finish(Activity.RESULT_OK, new Bundle());
                return;
            }
            if ("clipboard".equals(mode)) {
                checkClipboard(ctx);
                report("ALL CLIPBOARD REGRESSIONS PASSED");
                finish(Activity.RESULT_OK, new Bundle());
                return;
            }
            if (!"translation".equals(mode)) for (int dialect = 0; dialect <= 1; dialect++) {
                CountDownLatch latch = new CountDownLatch(1);
                boolean[] installed = {false}; String[] state = {""};
                OfflineVoice.INSTANCE.install(ctx, dialect, (ok, status) -> {
                    state[0] = status;
                    if (ok || status.indexOf("失败") >= 0) { installed[0] = ok; latch.countDown(); }
                    return Unit.INSTANCE;
                });
                require(latch.await(60, TimeUnit.SECONDS) && installed[0], "Voice install failed: " + state[0]);
                String id = dialect == 0 ? "mandarin" : "sichuan";
                File file = new File(ctx.getExternalFilesDir("offline-voice"), "test/" + id + ".wav");
                WaveData wave = WaveReader.Companion.readWave(file.getAbsolutePath());
                String text = OfflineVoice.INSTANCE.recognizeSamples(ctx, dialect, wave.getSamples(), wave.getSampleRate());
                require(!text.isEmpty(), "Empty offline result: " + id);
                if (dialect == 0) require(text.indexOf("介绍") >= 0 && text.indexOf("研究") >= 0, text);
                else require(text.indexOf("哥哥") >= 0 && text.indexOf("伴奏") >= 0, text);
                result.put(id, text); report("PASS offline " + id + ": " + text);
            }
            if (!"voice".equals(mode)) {
                RemoteModelManager manager = RemoteModelManager.getInstance();
                for (String language : new String[]{"zh", "ja", "ko"}) {
                    TranslateRemoteModel model = new TranslateRemoteModel.Builder(language).build();
                    if (!await(manager.isModelDownloaded(model), 30)) {
                        boolean paused;
                        try (Cursor cursor = ctx.getSystemService(DownloadManager.class).query(new DownloadManager.Query())) {
                            paused = cursor.moveToFirst() && cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) == DownloadManager.STATUS_PAUSED;
                        }
                        if (paused) await(manager.deleteDownloadedModel(model), 30);
                        report("Installing translation " + language);
                        await(manager.download(model, new DownloadConditions.Builder().build()), 240);
                    }
                    require(await(manager.isModelDownloaded(model), 30), "Missing model " + language);
                    report("PASS installed translation " + language);
                }
                // 直接 translate，不调用 downloadModelIfNeeded，验证本地模型。
                for (String[] entry : new String[][]{{"zh","en","你好"},{"zh","ja","你好"},{"zh","ko","你好"},{"ja","zh","こんにちは"},{"ko","zh","안녕하세요"}}) {
                    Translator client = Translation.getClient(new TranslatorOptions.Builder().setSourceLanguage(entry[0]).setTargetLanguage(entry[1]).build());
                    String translated;
                    try { translated = await(client.translate(entry[2]), 30); } finally { client.close(); }
                    require(!translated.isEmpty(), "Empty translation");
                    result.put(entry[0] + "-" + entry[1], translated);
                    report("PASS local translation " + entry[0] + "-" + entry[1] + ": " + translated);
                }
            }
            int count = -1; boolean hello = false; boolean keyboard = false;
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(ctx.getAssets().open("lexicon.txt"), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    count++;
                    if (line.startsWith("ni'hao 你好 ")) hello = true;
                    if (line.startsWith("jian'pan 键盘 ")) keyboard = true;
                }
            }
            require(count >= 69000 && hello && keyboard, "Missing common lexicon");
            result.put("lexicon_entries", count);
            if (!"translation".equals(mode)) require(ctx.getSharedPreferences("kongye", Context.MODE_PRIVATE).edit().putBoolean("voice_offline", true).commit(), "Preference save failed");
            Files.write(new File(ctx.getExternalFilesDir("offline-voice"), "verification-" + mode + ".json").toPath(), result.toString(2).getBytes(StandardCharsets.UTF_8));
            report("PASS lexicon: " + count + " entries");
            Bundle bundle = new Bundle(); bundle.putString("stream", "ALL OFFLINE RESOURCE CHECKS PASSED\n" + result + "\n"); finish(Activity.RESULT_OK, bundle);
        } catch (Throwable error) {
            Bundle bundle = new Bundle(); bundle.putString("stream", "FAILED: " + android.util.Log.getStackTraceString(error) + "\n"); finish(Activity.RESULT_CANCELED, bundle);
        }
    }

    private void checkComposition(Context ctx) throws Exception {
        java.util.concurrent.atomic.AtomicReference<Throwable> failure=new java.util.concurrent.atomic.AtomicReference<>();
        runOnMainSync(() -> {
            try {
                final int[] selected={-1};
                final PinyinTab.Preview[] preview={null};
                PinyinTab view=new PinyinTab(ctx,index -> {selected[0]=index;return Unit.INSTANCE;});
                view.setOnPreview(value -> {preview[0]=value;return Unit.INSTANCE;});
                float d=ctx.getResources().getDisplayMetrics().density;
                String spelling="ni'hao";
                view.set(spelling,-1);measureComposition(view,ctx);
                int shortHeight=view.getHeight();
                touchComposition(view,android.view.MotionEvent.ACTION_DOWN,18*d,12*d);
                touchComposition(view,android.view.MotionEvent.ACTION_UP,18*d,12*d);
                measureComposition(view,ctx);
                require(view.getExpanded() && view.getHeight()>shortHeight,"Tap did not expand spelling");
                android.graphics.Bitmap bitmap=android.graphics.Bitmap.createBitmap(view.getWidth(),view.getHeight(),android.graphics.Bitmap.Config.ARGB_8888);
                view.draw(new android.graphics.Canvas(bitmap));
                int orange=android.graphics.Color.rgb(240,73,44);int count=0;
                for(int y=0;y<bitmap.getHeight();y++) for(int x=0;x<bitmap.getWidth();x++) if(bitmap.getPixel(x,y)==orange) count++;
                require(count>20,"Expanded caret must use Kongye theme accent");bitmap.recycle();
                touchComposition(view,android.view.MotionEvent.ACTION_DOWN,view.getWidth()-15*d,13*d);
                touchComposition(view,android.view.MotionEvent.ACTION_UP,view.getWidth()-15*d,13*d);
                measureComposition(view,ctx);
                require(!view.getExpanded() && selected[0]==spelling.length(),"Collapse must return caret to input tail");
                bitmap=android.graphics.Bitmap.createBitmap(view.getWidth(),view.getHeight(),android.graphics.Bitmap.Config.ARGB_8888);
                view.draw(new android.graphics.Canvas(bitmap));count=0;
                for(int y=0;y<bitmap.getHeight();y++) for(int x=0;x<bitmap.getWidth();x++) if(bitmap.getPixel(x,y)==orange) count++;
                require(count==0,"Collapsed spelling must not draw an accent caret");bitmap.recycle();
                String longText="ni'hao'jin'tian'tian'qi'bu'cuo'wo'men'yi'qi'qu'gong'yuan'san'bu'ran'hou'chi'wan'fan";
                view.set(longText,-1);measureComposition(view,ctx);
                int compactWidth=view.getWidth();
                touchComposition(view,android.view.MotionEvent.ACTION_DOWN,15*d,12*d);
                touchComposition(view,android.view.MotionEvent.ACTION_UP,15*d,12*d);
                measureComposition(view,ctx);
                require(view.getWidth()>compactWidth && view.getHeight()>shortHeight*2,"Long spelling should expand and wrap");
                touchComposition(view,android.view.MotionEvent.ACTION_DOWN,30*d,35*d);
                touchComposition(view,android.view.MotionEvent.ACTION_MOVE,130*d,35*d);
                require(selected[0]>=0 && preview[0]!=null && !preview[0].getLine().isEmpty(),"Drag must select spelling and publish magnified text");
                touchComposition(view,android.view.MotionEvent.ACTION_UP,130*d,35*d);
                require(preview[0]==null,"Lens must dismiss after dragging");
                view.reset();require(!view.getExpanded(),"Reset must close expanded spelling");
            } catch(Throwable error) {failure.set(error);}
        });
        if(failure.get()!=null) throw new Exception("Composition editor regression",failure.get());
        report("PASS theme caret, compact tail, wrapped long spelling and drag magnification lifecycle");
    }
    private static void measureComposition(PinyinTab view,Context ctx) {
        view.measure(android.view.View.MeasureSpec.makeMeasureSpec(ctx.getResources().getDisplayMetrics().widthPixels,android.view.View.MeasureSpec.AT_MOST),android.view.View.MeasureSpec.makeMeasureSpec(0,android.view.View.MeasureSpec.UNSPECIFIED));
        view.layout(0,0,view.getMeasuredWidth(),view.getMeasuredHeight());
    }
    private static void touchComposition(PinyinTab view,int action,float x,float y) {
        long now=android.os.SystemClock.uptimeMillis();
        android.view.MotionEvent e=android.view.MotionEvent.obtain(now,now,action,x,y,0);
        view.onTouchEvent(e);e.recycle();
    }

    private void checkVoiceStart(Context ctx) throws Exception {
        java.lang.reflect.Field mutex = OfflineVoice.class.getDeclaredField("engineLock");
        mutex.setAccessible(true);
        java.util.concurrent.locks.Lock lock = (java.util.concurrent.locks.Lock)mutex.get(null);
        CountDownLatch captured = new CountDownLatch(1);
        OfflineVoice.Session session = new OfflineVoice.Session(ctx,0,new OfflineVoice.Listener() {
            @Override public void status(String value) {}
            @Override public void partial(String value) {}
            @Override public void result(String value) {}
            @Override public void level(float value) { captured.countDown(); }
            @Override public void spectrum(float[] values) {}
            @Override public void stopped(String error) {}
        });
        long start=android.os.SystemClock.elapsedRealtime();
        lock.lock();
        try {
            session.start();
            try { require(captured.await(3,TimeUnit.SECONDS),"Microphone waited for model lock"); }
            finally { session.cancel(); }
            long cancelled=android.os.SystemClock.elapsedRealtime()+2000;
            while(!session.isFinished() && android.os.SystemClock.elapsedRealtime()<cancelled) Thread.sleep(20);
            require(session.isFinished(),"Cancellation waited for the model lock");
        } finally { lock.unlock(); }
        report("PASS microphone sampling before model lock: " + (android.os.SystemClock.elapsedRealtime()-start) + " ms");
        long deadline=android.os.SystemClock.elapsedRealtime()+4000;
        while(!session.isFinished() && android.os.SystemClock.elapsedRealtime()<deadline) Thread.sleep(20);
        require(session.isFinished(),"Cancelled capture did not finish");
        File file=new File(ctx.getExternalFilesDir("offline-voice"),"test/mandarin.wav");
        WaveData wave=WaveReader.Companion.readWave(file.getAbsolutePath());
        long first=android.os.SystemClock.elapsedRealtime();
        String a=OfflineVoice.INSTANCE.recognizeSamples(ctx,0,wave.getSamples(),wave.getSampleRate());
        long firstMs=android.os.SystemClock.elapsedRealtime()-first;
        java.lang.reflect.Field cache=OfflineVoice.class.getDeclaredField("cachedEngine");
        cache.setAccessible(true); Object loaded=cache.get(null);
        long second=android.os.SystemClock.elapsedRealtime();
        String b=OfflineVoice.INSTANCE.recognizeSamples(ctx,0,wave.getSamples(),wave.getSampleRate());
        require(loaded!=null && loaded==cache.get(null),"Recognizer was recreated instead of reused");
        require(a.equals(b) && !b.isEmpty(),"Reused model result differs");
        report("PASS recognizer reused, cold+decode="+firstMs+" ms, warm decode="+(android.os.SystemClock.elapsedRealtime()-second)+" ms");
    }

    private void checkVoiceUi(Context ctx) throws Exception {
        java.util.concurrent.atomic.AtomicReference<Throwable> failure = new java.util.concurrent.atomic.AtomicReference<>();
        runOnMainSync(() -> {
            try {
                android.widget.EditText editor = new android.widget.EditText(ctx);
                editor.setText("abXYZcd"); editor.setSelection(2, 5);
                android.view.inputmethod.InputConnection input = editor.onCreateInputConnection(new android.view.inputmethod.EditorInfo());
                require(input != null, "Missing editable input connection");
                VoiceDraft cancelled = new VoiceDraft(input);
                require(cancelled.preview("你", false) && cancelled.preview("你好", false), "Preview rejected");
                require(editor.getText().toString().equals("ab你好cd"), "Preview duplicated or replaced surrounding text");
                cancelled.cancel();
                require(editor.getText().toString().equals("abXYZcd"), "Cancel did not restore selected text");
                require(editor.getSelectionStart() == 2 && editor.getSelectionEnd() == 5, "Cancel did not restore selection");
                editor.setText("前后"); editor.setSelection(1);
                VoiceDraft confirmed = new VoiceDraft(input);
                confirmed.preview("测试", false); confirmed.preview("测试通过", false); confirmed.confirm(); confirmed.cancel();
                require(editor.getText().toString().equals("前测试通过后"), "Confirm duplicated or removed preview");
                require(android.view.inputmethod.BaseInputConnection.getComposingSpanStart(editor.getText()) == -1, "Confirm left composing span");
                editor.setText("前后"); editor.setSelection(1);
                VoiceDraft moved = new VoiceDraft(input);
                moved.preview("语音", false); editor.setSelection(0); moved.preview("语音预览", false); moved.cancel();
                require(editor.getText().toString().equals("前后"), "Cursor movement broke cancellation");
            } catch (Throwable error) { failure.set(error); }
        });
        if (failure.get() != null) throw new Exception("Voice draft regression", failure.get());
        report("PASS composing preview, selected-text rollback, confirm once and cursor movement");
        int[] peaks = new int[2];
        int pass = 0;
        for (int frequency : new int[]{250, 2500}) {
            short[] pcm = new short[1600];
            for (int i=0;i<pcm.length;i++) pcm[i]=(short)(Math.sin(2*Math.PI*frequency*i/16000)*2000);
            float[] bands = VoiceSpectrum.INSTANCE.analyze(pcm,16000);
            int peak=0;
            for (int i=1;i<bands.length;i++) if(bands[i]>bands[peak]) peak=i;
            peaks[pass++]=peak;
        }
        require(peaks[0] < peaks[1], "Frequency bins do not distinguish low and high tones");
        float[] silent = VoiceSpectrum.INSTANCE.analyze(new short[1600],16000);
        for(float value:silent) require(value == 0, "Silence must not animate");
        float[] ascending = new float[17];
        for(int i=0;i<ascending.length;i++) ascending[i]=i/16f;
        float[] mirrored = VoiceSpectrum.INSTANCE.mirrored(ascending);
        for(int i=0;i<mirrored.length;i++) require(mirrored[i] == mirrored[mirrored.length-1-i], "Wave must respond equally on both sides");
        for(float value:VoiceSpectrum.INSTANCE.mirrored(silent)) require(value == 0, "Mirrored silence must stay flat");
        report("PASS fixed spectrum bands: low=" + peaks[0] + ", high=" + peaks[1] + ", silence=0");
        report("PASS mirrored display has equal left/right energy and quiet silence");
    }

    /** 独立缓存目录与独立首选项，不读取或改写用户剪贴板。 */
    private void checkClipboard(Context target) throws Exception {
        File directory = new File(target.getCacheDir(), "clipboard-regression");
        require(directory.isDirectory() || directory.mkdirs(), "Cannot create isolated test directory");
        Context isolated = new android.content.ContextWrapper(target) {
            @Override public File getFilesDir() { return directory; }
            @Override public Context getApplicationContext() { return this; }
            @Override public android.content.SharedPreferences getSharedPreferences(String name, int flags) {
                return target.getSharedPreferences("clipboard-regression-" + name, flags);
            }
        };
        File saved = new File(directory, "clipboard.json");
        saved.delete();
        ClipStore store = ClipStore.INSTANCE;
        java.lang.reflect.Field storeFile = ClipStore.class.getDeclaredField("file");
        storeFile.setAccessible(true);
        require(storeFile.get(null) == null, "Run clipboard regression in a fresh instrumentation process");
        store.load(isolated);
        require(saved.equals(storeFile.get(null)), "Refusing to touch a non-test clipboard store");
        store.getItems().clear();
        store.add("pin regression");
        Clip stale = store.getItems().get(0);
        store.add("pin regression"); // 面板仍持有旧对象，系统复制已经生成了新记录。
        store.togglePin(stale);
        require(store.list("置顶", "").size() == 1, "Stale card pin was lost");
        require(store.getItems().get(0).getPinned(), "Stored record must be pinned");
        require(store.tabs().indexOf("图片") == store.tabs().indexOf("文本") + 1, "Image category must follow text");
        report("PASS stale-card pin and pinned category");
        for (int n = 0; n < 80; n++) store.togglePin(store.getItems().get(0));
        java.lang.reflect.Field field = ClipStore.class.getDeclaredField("writer");
        field.setAccessible(true);
        java.util.concurrent.ExecutorService writer = (java.util.concurrent.ExecutorService)field.get(null);
        writer.submit(() -> {}).get(10, TimeUnit.SECONDS);
        org.json.JSONArray json = new org.json.JSONArray(new String(Files.readAllBytes(saved.toPath()), StandardCharsets.UTF_8));
        require(json.length() == 1 && json.getJSONObject(0).getBoolean("p"), "Latest pin state was overwritten by an older save");
        report("PASS 80 queued atomic writes preserve final pinned state");
        store.addCategory("测试长期保存");
        store.add("old card");
        Clip staleCategory = store.getItems().get(0);
        store.add("old card");
        store.setCategory(staleCategory, "测试长期保存");
        store.update(staleCategory, "saved updated card");
        store.addCustom("manual saved card", "测试长期保存");
        File image = new File(store.getDir(), "regression.png");
        Files.write(image.toPath(), new byte[]{1,2,3});
        store.addImage(image.getName());
        store.setCategory(store.getItems().get(0), "测试长期保存");
        for(int n=0;n<ClipStore.MAX+12;n++) store.add("ordinary history " + n);
        require(store.historyCount()==ClipStore.MAX, "History capacity must exclude saved entries");
        require(store.list("测试长期保存", "").size()==3, "Categorized text/image was evicted");
        require(image.exists(), "Saved category image was deleted");
        require(store.list("置顶", "").size()==1, "Pinned text was evicted");
        require(store.list("全部", "ordinary history 0").isEmpty(), "Old history was not evicted");
        writer.submit(() -> {}).get(30, TimeUnit.SECONDS);
        json = new org.json.JSONArray(new String(Files.readAllBytes(saved.toPath()), StandardCharsets.UTF_8));
        require(json.length()==ClipStore.MAX+4, "Saved and history records did not persist together");
        store.getItems().clear(); storeFile.set(null,null); store.load(isolated);
        require(store.list("测试长期保存", "").size()==3, "Saved entries missing after reload");
        store.clearUnpinned();
        require(store.historyCount()==0 && store.getItems().size()==4, "Clear history removed saved entries");
        require(image.exists(), "Clear history removed a saved image");
        report("PASS custom add, stale-card category/edit, >500 history, saved image, reload and history clear");
        android.content.SharedPreferences clipPrefs=Prefs.INSTANCE.of(isolated);
        clipPrefs.edit().putInt(V3Prefs.CLIP_LIMIT,100).putInt(V3Prefs.CLIP_DAYS,1).commit();
        for(int n=0;n<120;n++) store.add("new retention history "+n);
        require(store.historyCount()==100,"Configured history limit was ignored");
        for(Clip item:store.getItems()) if(!store.isSaved(item)) item.setTime(System.currentTimeMillis()-2*86400000L);
        store.prune();
        require(store.historyCount()==0 && store.getItems().size()==4,"Retention deleted saved clips or retained expired history");
        require(image.exists(),"Retention deleted a saved category image");
        clipPrefs.edit().remove(V3Prefs.CLIP_LIMIT).remove(V3Prefs.CLIP_DAYS).commit();
        report("PASS configurable history capacity, age expiry and preserved pinned/custom entries");

        checkRemoteDeletion();
        store.getItems().clear(); store.removeCategory("测试长期保存");
        writer.submit(() -> {}).get(30, TimeUnit.SECONDS);
        image.delete();
        saved.delete();
        new File(directory, "clips").delete();
        directory.delete();
    }
    private void checkRemoteDeletion() throws Exception {
        java.util.List<android.view.KeyEvent> events = new java.util.ArrayList<>();
        int[] deleteApiCalls={0};
        StringBuilder text = new StringBuilder("你好😀abc");
        android.view.inputmethod.InputConnection connection = new android.view.inputmethod.BaseInputConnection(new android.view.View(getTargetContext()),false) {
            // Reproduce UU: only DEL-up reaches the remote; deleteSurroundingText
            // ignores its requested length; the proxy exposes the locally typed text.
            @Override public boolean sendKeyEvent(android.view.KeyEvent event) {
                events.add(event);
                if(event.getAction()==android.view.KeyEvent.ACTION_UP && event.getKeyCode()==android.view.KeyEvent.KEYCODE_DEL && text.length()>0) {
                    text.delete(text.offsetByCodePoints(text.length(),-1),text.length());
                }
                return true;
            }
            @Override public CharSequence getTextBeforeCursor(int count,int flags) {return text.toString();}
            @Override public CharSequence getTextAfterCursor(int count,int flags) {return "";}
            @Override public boolean deleteSurroundingTextInCodePoints(int before,int after) { deleteApiCalls[0]++; return true; }
            @Override public boolean deleteSurroundingText(int before,int after) { deleteApiCalls[0]++; return true; }
            @Override public CharSequence getSelectedText(int flags) { return null; }
        };
        runOnMainSync(() -> {
            EditorDeletion.INSTANCE.delete(connection,"com.netease.uuremote");
            require(events.size()==2 && text.toString().equals("你好😀ab"),"UU backspace must send one DEL-up");
            events.clear();
            require(EditorDeletion.INSTANCE.clear(connection,"com.netease.uuremote"),"Remote clear rejected known text");
            require(text.length()==0 && events.size()==10,"Clear must send one backspace per code point, not ignored Ctrl+A");
            for(android.view.KeyEvent event:events) require(event.getKeyCode()==android.view.KeyEvent.KEYCODE_DEL && !event.isCtrlPressed(),"UU clear emitted unsupported shortcut");
            require(deleteApiCalls[0]==0,"Remote must bypass unsupported text deletion APIs");
            events.clear();
            require(!EditorDeletion.INSTANCE.clear(connection,"com.netease.uuremote") && events.isEmpty(),"Unknown remote text must not cause blind deletes");
            EditorDeletion.INSTANCE.delete(connection,"com.kongye.keyboard");
            require(deleteApiCalls[0]==1 && events.isEmpty(),"Normal editors must keep code-point deletion");
            text.append("x".repeat(48));
            EditorDeletion.INSTANCE.clear(connection,"com.netease.uuremote");
            require(text.length()==32,"Long clear must yield after first 16 keys");
            EditorDeletion.INSTANCE.cancel();
        });
        Thread.sleep(60);waitForIdleSync();
        require(text.length()==32,"Canceled clear kept deleting");
        events.clear();
        runOnMainSync(() -> EditorDeletion.INSTANCE.clear(connection,"com.netease.uuremote"));
        // Wait for the next frame without blocking the main looper.
        Thread.sleep(100);waitForIdleSync();
        require(text.length()==0 && events.size()==64,"Chunked remote clear did not finish");
        report("PASS actual UU filtering model: code-point backspace clear, unknown text, cancellation, chunking, normal editors");
    }
}
