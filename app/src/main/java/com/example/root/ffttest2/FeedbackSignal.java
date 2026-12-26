package com.example.root.ffttest2;

import static com.example.root.ffttest2.Constants.LOG;

import android.util.Log;

import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedList;

public class FeedbackSignal {

    /**
     * One decoded acoustic ACK, including the channel quality it reported.
     *
     * <p>The ACK is the sender's only measurement of the acoustic path, so it
     * carries both the expanded usable bins and a 0-100 quality value assembled
     * from the peak tone SNR and the width of the band that survived. The router
     * records exactly one of these per transmitted message, not one per
     * sounding retry.
     */
    public static final class AckResult {
        /** Expanded usable bins, or {@code {-1,-1}} when the ACK was unusable. */
        public final int[] bins;
        /** Best raw ACK tone SNR, in the same units as FEEDBACK_SNR_THRESH. */
        public final double bestSnr;
        /** Best SNR normalised to 0-100. */
        public final int normalisedSnr;
        /** How many feedback tones survived the threshold and adjacency filter. */
        public final int detectedTones;
        /** Width of the selected band, in bins. */
        public final int bandwidthBins;
        /** Combined SNR + bandwidth score in 0-100, for MoE.recordResult. */
        public final int channelQuality;

        AckResult(int[] bins, double bestSnr, int normalisedSnr, int detectedTones,
                  int bandwidthBins, int channelQuality) {
            this.bins = bins;
            this.bestSnr = bestSnr;
            this.normalisedSnr = normalisedSnr;
            this.detectedTones = detectedTones;
            this.bandwidthBins = bandwidthBins;
            this.channelQuality = channelQuality;
        }

        public boolean isValid() {
            return bins != null && bins.length >= 1 && bins[0] != -1;
        }
    }

    /**
     * Result of decoding the feedback tones, before they are expanded into the
     * full usable band. Keeping the peak SNR and tone count alongside the edge
     * frequencies lets the sender score the acoustic link without decoding the
     * signal a second time.
     */
    public static final class FeedbackParse {
        public final int[] freqs;
        public final double bestSnr;
        public final int detectedTones;
        public final int normalisedSnr;

        FeedbackParse(int[] freqs, double bestSnr, int detectedTones, int normalisedSnr) {
            this.freqs = freqs;
            this.bestSnr = bestSnr;
            this.detectedTones = detectedTones;
            this.normalisedSnr = normalisedSnr;
        }
    }

    public static AckResult extractSignal(double[] rec, int start_point, int m_attempt) {
        double[] preamble = PreambleGen.preamble_d();
        int end_point = start_point+preamble.length-1;
        Log.e("extract",start_point+","+end_point+","+rec.length);
        if (end_point-1 > rec.length || start_point < 0) {
            Utils.log("Error extracting preamble from feedback signal");
            FileOperations.writetofile(MainActivity.av, new int[]{-1,-1},
                    Utils.genName(Constants.SignalType.FeedbackFreqs,m_attempt)+".txt");
            return new AckResult(new int[]{-1,-1}, 0, 0, 0, 0, 0);
        }
        double[] preamble_rx = Utils.segment(rec, start_point, end_point);

        //////////////////////////////////////////////////////////////////////////

        int rec_start = start_point+preamble.length+Constants.ChirpGap+1;
        int rec_end = rec_start+(int)((Constants.fbackTime/1000.0)*Constants.fs)-1;
        int rec_len = (rec_end - rec_start)+1;
        Log.e(LOG, rec.length+","+rec_start+","+rec_end+","+rec_len);

        if (rec_end-1 > rec.length || rec_start < 0) {
            Utils.log("Error extracting feedback from feedback signal");
            FileOperations.writetofile(MainActivity.av, new int[]{-1,-1},
                    Utils.genName(Constants.SignalType.FeedbackFreqs,m_attempt)+".txt");
            return new AckResult(new int[]{-1,-1}, 0, 0, 0, 0, 0);
        }
        double[] feedback = Utils.segment(rec, rec_start-1, rec_end-1);

        FeedbackParse parse = parse_signal(preamble_rx, feedback);
        int[] freqs = parse.freqs;
        // Keep the raw ACK SNR available for diagnostics even when the band
        // cannot be expanded (for example a malformed edge pair).
        Constants.acousticSNR = (float) parse.bestSnr;

        if (freqs.length == 2 && freqs[0] != -1) {
            FileOperations.writetofile(MainActivity.av, freqs,
                    Utils.genName(Constants.SignalType.FeedbackFreqs,m_attempt)+".txt");

            freqs[0]=(int)Math.ceil(freqs[0]/(double)Constants.inc)*Constants.inc;
            freqs[1]=(int)Math.floor(freqs[1]/(double)Constants.inc)*Constants.inc;

            int[] freqs_all = expand_freqs(freqs);

            FileOperations.writetofile(MainActivity.av, freqs_all,
                    Utils.genName(Constants.SignalType.ExactFeedbackFreqs,m_attempt)+".txt");

            int[] bins_all = Utils.freqs2bins(freqs_all);
            int referenceBins = Constants.subcarrier_number_default > 0
                    ? Constants.subcarrier_number_default
                    : Math.max(1, bins_all.length);
            int quality = MoE.channelQuality(parse.bestSnr, Constants.FEEDBACK_SNR_THRESH,
                    bins_all.length, referenceBins);
            Utils.log("MoE acoustic ACK: rawSnr="
                    + String.format(java.util.Locale.US, "%.1f", parse.bestSnr)
                    + " normalised=" + parse.normalisedSnr
                    + " tones=" + parse.detectedTones
                    + " bandwidthBins=" + bins_all.length + "/" + referenceBins
                    + " quality=" + quality);
            OfflineLogCollector.metric("ACOUSTIC", "ACK_SNR",
                    "ack=1 raw_snr_db=" + String.format(java.util.Locale.US, "%.2f", parse.bestSnr)
                            + " normalised_snr=" + parse.normalisedSnr
                            + " tones=" + parse.detectedTones
                            + " bandwidth_bins=" + bins_all.length
                            + " reference_bins=" + referenceBins
                            + " quality=" + quality);
            return new AckResult(bins_all, parse.bestSnr, parse.normalisedSnr,
                    parse.detectedTones, bins_all.length, quality);
        }
        else {
            FileOperations.writetofile(MainActivity.av, new int[]{-1,-1},
                    Utils.genName(Constants.SignalType.FeedbackFreqs,m_attempt)+".txt");
            OfflineLogCollector.metric("ACOUSTIC", "ACK_SNR",
                    "ack=0 raw_snr_db=" + String.format(java.util.Locale.US, "%.2f", parse.bestSnr)
                            + " normalised_snr=" + parse.normalisedSnr
                            + " tones=" + parse.detectedTones
                            + " bandwidth_bins=0 quality=0");
            return new AckResult(new int[]{-1, -1}, parse.bestSnr, parse.normalisedSnr,
                    parse.detectedTones, 0, 0);
        }
    }

    /**
     * Backward-compatible wrapper for callers that only need the bins. New code
     * should use {@link #extractSignal} so the ACK's channel quality is not lost.
     */
    public static int[] extractSignalHelper(double[] rec, int start_point, int m_attempt) {
        return extractSignal(rec, start_point, m_attempt).bins;
    }

    public static int[] expand_freqs(int[] freqs) {
        int freqSpacing = Constants.fs/Constants.Ns;
        int numbins = (freqs[freqs.length-1]-freqs[0])/freqSpacing;

        int[] out = new int[numbins+1];
        for (int i = 0; i <= numbins; i++) {
            out[i] = freqs[0]+(i*freqSpacing);
        }
        return out;
    }

    public static short[] encodeFeedbackSignal(int fbegin, int fend, int len_ms, boolean preamble, int m_attempt) {
        int len = (int)((len_ms/1000.0)*Constants.fs);
        if (preamble) {
            len += ((Constants.preambleTime/1000.0)*Constants.fs)+Constants.ChirpGap;
        }
        short[] txsig = new short[len];

        int counter = 0;
        if (preamble) {
            for (Short s : PreambleGen.preamble_s()) {
                txsig[counter++] = s;
            }
            counter += Constants.ChirpGap;
        }

        fbegin=Constants.f_range[0]+(fbegin*Constants.inc);
        fend=Constants.f_range[0]+(fend*Constants.inc);

        fbegin=Math.round(fbegin/10)*10;
        fend=Math.round(fend/10)*10;

        // encode the feedback frequencies
        int freqs[] = new int[]{fbegin,fend};
        int fbackLen=(int)((Constants.fbackTime/1000.0)*Constants.fs);
        for (int freq = 0; freq < freqs.length; freq++) {
            int ff = freqs[freq];
            for (int i = counter; i < len; i++) {
                txsig[i] += (Math.sin(2.0 * Math.PI * ff * ((double)i / Constants.fs)))*(32767/2);
            }
        }

        short[] feedback = new short[fbackLen];
        for (int i = 0; i < feedback.length; i++) {
            feedback[i] = txsig[counter++];
        }

        double[] spec_fback = Utils.fftnative_short(feedback, feedback.length);
        double[] spec_fback_db = Utils.mag2db(spec_fback);

        FileOperations.writetofile(MainActivity.av, txsig, Utils.genName(Constants.SignalType.Feedback,m_attempt)+".txt");

        // plot transmitted frequencies
        int finalFbegin = fbegin;
        int finalFend = fend;
        MainActivity.av.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                Display.plotSpectrum(Constants.gview3, spec_fback_db, true, MainActivity.av.getResources().getColor(R.color.purple_500),
                        "Tx feedback "+finalFbegin+","+finalFend);
                Display.plotVerticalLine(Constants.gview3, Constants.f_seq.get(Constants.nbin1_chanest -2));
                Display.plotVerticalLine(Constants.gview3, Constants.f_seq.get(Constants.nbin2_chanest +2));
            }
        });

        return txsig;
    }

    public static FeedbackParse parse_signal(double[] preamble, double[] feedback) {
        Log.e(LOG,"FeedbackSignal_parse_signal");

        double[] preamble_spec = Utils.fftnative_double(preamble, preamble.length);

        double[] feedback_spec = Utils.fftnative_double(feedback, feedback.length);

        double[] preamble_spec_db = Utils.mag2db(preamble_spec);
        double[] feedback_spec_db = Utils.mag2db(feedback_spec);

        FeedbackParse parse = decodeFeedbackSignalDetailed(feedback_spec_db);
        int[] freqs = parse.freqs;

        if (freqs.length==2) {
            Utils.log("feedback freqs " + freqs[0] + "," + freqs[freqs.length - 1]);
        }
        else {
            Utils.log("no frequencies selected");
        }

        (MainActivity.av).runOnUiThread(new Runnable() {
            @Override
            public void run() {
                Constants.gview2.removeAllSeries();
                Constants.gview3.removeAllSeries();
                Constants.gview2.setTitle("");
                Constants.gview3.setTitle("");
                Display.plotSpectrum(Constants.gview, preamble_spec_db, true, MainActivity.av.getResources().getColor(R.color.purple_500),"");

                Display.plotVerticalLine(Constants.gview, Constants.f_seq.get(Constants.nbin1_chanest));
                Display.plotVerticalLine(Constants.gview, Constants.f_seq.get(Constants.nbin2_chanest));

                if (freqs.length==2) {
                    Display.plotSpectrum(Constants.gview2, feedback_spec_db, true, MainActivity.av.getResources().getColor(R.color.purple_500),
                            "Rx Feedback " + freqs[0] + "," + freqs[freqs.length - 1]);
                }
                else {
                    Display.plotSpectrum(Constants.gview2, feedback_spec_db, true, MainActivity.av.getResources().getColor(R.color.purple_500),
                            "Rx Feedback");
                }

                Display.plotVerticalLine(Constants.gview2, Constants.f_seq.get(Constants.nbin1_default -2));
                Display.plotVerticalLine(Constants.gview2, Constants.f_seq.get(Constants.nbin2_default +2));
            }
        });

        return parse;
    }

    /**
     * Decode the feedback spectrum and keep the measured quality alongside the
     * selected edges. {@link #decodeFeedbackSignal(double[])} is the thin
     * frequency-only wrapper retained for the signal-validity check.
     */
    public static FeedbackParse decodeFeedbackSignalDetailed(double[] feedback_spec_db) {

        LinkedList<Bin> bins = new LinkedList<>();
        double[] smooth_sig = feedback_spec_db;

        int feedbackFreqSpacing = Constants.fs/feedback_spec_db.length;
        int startIdx = Constants.f_range[0]/feedbackFreqSpacing;
        int endIdx = Constants.f_range[1]/feedbackFreqSpacing;

        for (int i = startIdx; i < endIdx; i++) {
            int freq = i*feedbackFreqSpacing;

            double signal = smooth_sig[i];
            double[] noise1 = Utils.segment(smooth_sig,i-5,i-2);
            double[] noise2 = Utils.segment(smooth_sig,i+2,i+5);

            double val=0;
            for(Double d : noise1) {
                val+=d;
            }
            for(Double d : noise2) {
                val+=d;
            }
            double noise = val / (noise1.length+noise2.length);

            double snr = signal-noise;
            double prom = getProm(smooth_sig,i,i-2,i+2);

            if (snr >= Constants.FEEDBACK_SNR_THRESH) {
                bins.add(new Bin(freq, snr, signal, noise, prom));
            }
        }

        Collections.sort(bins, new Comparator<Bin>() {
            @Override
            public int compare(Bin c1, Bin c2) {
                double met1 = c1.prom+c1.snr;
                double met2 = c2.prom+c2.snr;
                if (met1 > met2) {return 1;}
                else if (met1 == met2) {return 0;}
                else {return -1;}
            }
        });

        LinkedList<Integer> remove=new LinkedList<>();
        for (int i = bins.size()-1; i >= 1; i--) {
            if (Math.abs(bins.get(i).freq - bins.get(i-1).freq)==feedbackFreqSpacing) {
                if (bins.get(i).snr > bins.get(i-1).snr) {
                    remove.add(i);
                }
                else {
                    remove.add(i-1);
                }
            }
        }

        for (Integer i : remove) {
            bins.remove(bins.get(i));
        }

        // The feedback signal is exactly what the acoustic expert can tell the
        // router about the water column: each accepted bin carries
        // snr = signal - noise, and how many bins clear the threshold is how many
        // usable subcarriers the channel offered. Keep both values in the parse
        // result so the once-per-message feedback record can use them. This
        // method stays side-effect free because Utils.isLegit() calls it on
        // every candidate.
        double best = 0;
        for (Bin bin : bins) {
            if (bin != null && bin.snr > best) best = bin.snr;
        }
        int normalised = MoE.normaliseSnr(best, Constants.FEEDBACK_SNR_THRESH);

        if (bins.size() >= 2) {
            int f1 = bins.get(bins.size() - 1).freq;
            int f2 = bins.get(bins.size() - 2).freq;
            double s1 = bins.get(bins.size() - 1).snr;
            double s2 = bins.get(bins.size() - 2).snr;

            Bin nf1 = search(bins, f1 / 2);
            Bin nf2 = search(bins, f2 / 2);
            if (nf1 != null && nf1.snr > s1) {
                f1 = nf1.freq;
                s1 = nf1.snr;
            }
            if (nf2 != null && nf2.snr > s2) {
                f2 = nf2.freq;
                s2 = nf2.snr;
            }

            if (s1 >= Constants.FEEDBACK_SNR_THRESH && s2 >= Constants.FEEDBACK_SNR_THRESH) {
                if (f1 > f2) {
                    return new FeedbackParse(new int[]{f2, f1}, best, bins.size(), normalised);
                }
                return new FeedbackParse(new int[]{f1, f2}, best, bins.size(), normalised);
            }
        }
        else if (bins.size() == 1) {
            return new FeedbackParse(
                    new int[]{bins.get(0).freq, bins.get(0).freq},
                    best, bins.size(), normalised);
        }
        return new FeedbackParse(new int[]{-1,-1}, best, bins.size(), normalised);
    }

    /**
     * Frequency-only wrapper used by the candidate-validity check.
     */
    public static int[] decodeFeedbackSignal(double[] feedback_spec_db) {
        return decodeFeedbackSignalDetailed(feedback_spec_db).freqs;
    }

    public static Bin search(LinkedList<Bin> bins, int freq) {
        for (Bin bin : bins) {
            if (bin.freq == freq) {
                return bin;
            }
        }
        return null;
    }

    private static class Bin {
        int freq;
        double snr;
        double signal;
        double noise;
        double prom;
        public Bin(int freq, double snr, double signal, double noise, double prom) {
            this.freq = freq;
            this.snr = snr;
            this.signal = signal;
            this.noise = noise;
            this.prom = prom;
        }
    }

    public static double getProm(double[] ar, int peakloc, int beginloc, int endloc) {
        double peakval = ar[peakloc];
        int leftmarker = 0;
        int rightmarker = endloc;
        for (int i = peakloc-1; i >= beginloc ; i--) {
            if (ar[i] >= peakval) {
                leftmarker=i;
                break;
            }
        }
        for(int i = peakloc+1; i < endloc; i++) {
            if (ar[i] >= peakval) {
                rightmarker=i;
                break;
            }
        }

        double leftmin=ar[beginloc];
        double rightmin=ar[endloc];
        for(int i = beginloc; i < leftmarker; i++) {
            if (ar[i] < leftmin) {
                leftmin=ar[i];
            }
        }

        for(int i = rightmarker; i<endloc; i++) {
            if (ar[i] < rightmin) {
                rightmin=ar[i];
            }
        }

        double ref = leftmin > rightmin ? leftmin : rightmin;

        double out = peakval - ref;

        return out;
    }
}
