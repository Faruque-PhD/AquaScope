package com.example.root.ffttest2;

import android.app.Activity;
import android.util.Log;

import java.util.Arrays;

public class ChannelEstimate {

    /**
     * A sounding measurement: the bins the receiver will acknowledge plus the
     * quality of the preamble that carried them.
     *
     * <p>The acoustic expert's SNR comes from the OFDM preamble, not from a
     * separate sensor. The usable width is how many subcarriers clear the same
     * threshold that {@link Fre_adaptation#select_fre_bins} applies, so a link
     * with one strong bin is not scored as equivalent to a full-band channel.
     */
    public static final class Quality {
        /** Selected bin indices, or {@code {-1,-1}} / empty when nothing was usable. */
        public final int[] selected;
        public final double bestSnr;
        public final int normalisedSnr;
        public final int usableBins;
        public final int referenceBins;
        public final int channelQuality;

        Quality(int[] selected, double bestSnr, int normalisedSnr,
                int usableBins, int referenceBins, int channelQuality) {
            this.selected = selected;
            this.bestSnr = bestSnr;
            this.normalisedSnr = normalisedSnr;
            this.usableBins = usableBins;
            this.referenceBins = referenceBins;
            this.channelQuality = channelQuality;
        }

        public boolean isValid() {
            return selected != null && selected.length > 0 && selected[0] != -1;
        }
    }

    /**
     * Frequency-only wrapper retained for existing callers. New code should use
     * {@link #estimate} so the preamble quality reaches the router.
     */
    public static int[] extractSignal_withsymbol_helper(Activity av, double[] rec, int start_point, int m_attempt) {
        return estimate(av, rec, start_point, m_attempt).selected;
    }

    public static Quality estimate(Activity av, double[] rec, int start_point, int m_attempt) {
        int rx_preamble_start = start_point;
        rx_preamble_start+=240;

        int rx_preamble_end = rx_preamble_start + (int) (((Constants.preambleTime / 1000.0) * Constants.fs)) - 1;

        if (rx_preamble_end - 1 > rec.length || rx_preamble_start < 0) {
            Utils.log("Error extracting preamble from sounding signal " + rx_preamble_start + "," + rx_preamble_end);
            return emptyQuality();
        }

        ////////////////////////////////////////////////////////////////////////////////////

        int rx_sym_start = rx_preamble_end + Constants.ChirpGap + 1;
        int rx_sym_end = rx_sym_start + ((Constants.Ns + Constants.Cp)* Constants.chanest_symreps) - 1;

        if (rx_sym_end - 1 > rec.length || rx_sym_start < 0) {
            Utils.log("Error extracting preamble from sounding signal");
            return emptyQuality();
        }

        double[] rx_symbols = Utils.segment(rec, rx_sym_start, rx_sym_end);
        rx_symbols = Utils.div(rx_symbols,30000);

        if(Constants.allowLog) {
            FileOperations.writetofile(MainActivity.av, Arrays.toString(rx_symbols),
                    Utils.genName(Constants.SignalType.SNR_Raw_Data, m_attempt) + ".txt");
            plotRxSyms(av, rx_symbols);
        }

        int freqSpacing = Constants.fs/Constants.Ns;
        int[] fseq = Utils.linspace(Constants.f_range[0],freqSpacing,Constants.f_range[1]);

        double[] snrs=null;
        int thresh=0;
        Log.e("asdf","SNR METHOD "+Constants.snr_method);
        int cc=Constants.Cp;
        double [][][] spec_est = new double[2][Constants.subcarrier_number_default][Constants.chanest_symreps];
        for (int i = 0; i < Constants.chanest_symreps; i++) {
            Log.e("asdf","fft "+cc+","+(cc+Constants.Ns-1)+","+rx_symbols.length);
            double[] seg = Utils.segment(rx_symbols,cc,cc+Constants.Ns-1);
            double[][] spec = Utils.fftcomplexoutnative_double(seg,seg.length);

            int bin_counter=0;
            for (Integer bin : Constants.valid_carrier_default) {
                double realPart=spec[0][bin];
                double imagPart=spec[1][bin];
                spec_est[0][bin_counter][i] = realPart;
                spec_est[1][bin_counter++][i] = imagPart;
            }
            cc+=Constants.Ns+Constants.Cp;
        }

        snrs = SNR_freq.calculate_snr(spec_est, Constants.pn60_syms, 1, Constants.chanest_symreps);

        plotSNR(av, snrs, Constants.Ns);

        thresh=Constants.SNR_THRESH2; // TODO change this to change the sensitivity

        if(Constants.allowLog) {
            FileOperations.writetofile(MainActivity.av, Constants.snr_method + "",
                    Utils.genName(Constants.SignalType.SNRMethod, m_attempt) + ".txt");
        }

        int[] freqs = new int[]{-1,-1};
        int[] selected = null;
        selected = Fre_adaptation.select_fre_bins(snrs, thresh);

        if (selected.length==2&&selected[0] != -1 && selected[1] != -1) {
            if (selected[1]-selected[0]==1) {
                if (selected[0] > 0) {
                    selected[0] -= 1;
                }
                else {
                    selected[1] += 1;
                }
            }
            freqs = new int[selected.length];
            for (int i = 0; i < selected.length; i++) {
                freqs[i] = fseq[selected[i]];
            }
        }
        if(Constants.allowLog) {
            FileOperations.writetofile(MainActivity.av, Utils.trim(Arrays.toString(snrs)),
                    Utils.genName(Constants.SignalType.SNRs, m_attempt) + ".txt");
            FileOperations.writetofile(MainActivity.av, freqs,
                    Utils.genName(Constants.SignalType.FreqEsts, m_attempt) + ".txt");
        }

        // Fold the preamble measurement into one value the router can consume.
        // bestSnr reflects the strongest subcarrier; usableBins/referenceBins
        // reflects how much of the band survived, so a narrow but strong link is
        // not scored like a full-band one.
        double bestSnr = 0;
        int usableBins = 0;
        for (double snr : snrs) {
            if (snr > bestSnr) bestSnr = snr;
            if (snr >= thresh) usableBins++;
        }
        int referenceBins = Math.max(1, snrs.length);
        int normalised = MoE.normaliseSnr(bestSnr, thresh);
        int quality = MoE.channelQuality(bestSnr, thresh, usableBins, referenceBins);
        Utils.log("MoE acoustic preamble: rawSnr="
                + String.format(java.util.Locale.US, "%.1f", bestSnr)
                + " normalised=" + normalised
                + " usableBins=" + usableBins + "/" + referenceBins
                + " quality=" + quality);
        OfflineLogCollector.metric("ACOUSTIC", "PREAMBLE_SNR",
                "raw_snr_db=" + String.format(java.util.Locale.US, "%.2f", bestSnr)
                        + " normalised_snr=" + normalised
                        + " usable_bins=" + usableBins
                        + " reference_bins=" + referenceBins
                        + " quality=" + quality);

        return new Quality(selected, bestSnr, normalised, usableBins, referenceBins, quality);
    }

    private static Quality emptyQuality() {
        int referenceBins = Math.max(1, Constants.subcarrier_number_default);
        return new Quality(new int[]{}, 0, 0, 0, referenceBins, 0);
    }

    public static void plotSNR(Activity av, double[] snr, int speclen) {
        av.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                Display.plotSNR(Constants.gview4, snr, speclen, true,
                        MainActivity.av.getResources().getColor(R.color.red), "SNR");
            }
        });
    }

    public static void plotRxSyms(Activity av, double[] rx_symbols) {
        double[] finalRx_symbols = rx_symbols;
        av.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                int cc=Constants.Cp;
                for (int i = 0; i < Constants.chanest_symreps; i++) {
                    double[] seg = Utils.segment(finalRx_symbols, cc, cc + Constants.Ns - 1);
                    double[] spec = Utils.mag2db(Utils.fftnative_double(seg,seg.length));
                    if (i==0) {
                        Display.plotSpectrum(Constants.gview2, spec, true,
                                MainActivity.av.getResources().getColor(R.color.red), "RXSpec");
                    }
                    else if (i==1) {
                        Display.plotSpectrum(Constants.gview2, spec, false,
                                MainActivity.av.getResources().getColor(R.color.orange), "RXSpec");
                    }
                    else if (i==2) {
                        Display.plotSpectrum(Constants.gview2, spec, false,
                                MainActivity.av.getResources().getColor(R.color.yellow), "RXSpec");
                    }
                    else if (i==3) {
                        Display.plotSpectrum(Constants.gview2, spec, false,
                                MainActivity.av.getResources().getColor(R.color.green), "RXSpec");
                    }
                    else if (i==4) {
                        Display.plotSpectrum(Constants.gview2, spec, false,
                                MainActivity.av.getResources().getColor(R.color.blue), "RXSpec");
                    }
                    else if (i==5) {
                        Display.plotSpectrum(Constants.gview2, spec, false,
                                MainActivity.av.getResources().getColor(R.color.purple), "RXSpec");
                    }
                    else if (i==6) {
                        Display.plotSpectrum(Constants.gview2, spec, false,
                                MainActivity.av.getResources().getColor(R.color.black), "RXSpec");
                    }
                    else {
                        Display.plotSpectrum(Constants.gview2, spec, false,
                                MainActivity.av.getResources().getColor(R.color.purple_500), "Symbol");
                    }
                    cc+=Constants.Ns+Constants.Cp;
                    break;
                }
            }
        });
    }
}
