package io.github.dsheirer.dsp.c4fm;

import io.github.dsheirer.dsp.symbol.Dibit;

/**
 * C4FM message framer base class.
 */
public abstract class C4FMMessageFramer
{
    /**
     * Process the symbol
     * @param symbol decision
     * @return true if the framer emits a valid message that includes this symbol, so that corrective measurement
     * can be sent to a feedback decoder.
     */
    public abstract boolean process(Dibit symbol);

    /**
     * Process the symbol decision along with the soft symbol it was decided from.  Framers that can use soft symbols
     * (ie soft decision decoding) override this method.  Default implementation discards the soft symbol.
     * @param symbol decision
     * @param softSymbol equalized soft symbol in radians
     * @return true if the framer emits a valid message that includes this symbol.
     */
    public boolean process(Dibit symbol, float softSymbol)
    {
        return process(symbol);
    }

    /**
     * Process the symbol decision along with the soft symbol it was decided from and the soft symbol reliability (ie
     * inverse of the soft symbol noise variance).  Framers that can weight soft decision decoding override this method.
     * Default implementation discards the reliability.
     * @param symbol decision
     * @param softSymbol equalized soft symbol in radians
     * @param reliability of the soft symbol
     * @return true if the framer emits a valid message that includes this symbol.
     */
    public boolean process(Dibit symbol, float softSymbol, float reliability)
    {
        return process(symbol, softSymbol);
    }

    /**
     * A sync pattern is detected
     */
    public abstract void syncDetected();
}
