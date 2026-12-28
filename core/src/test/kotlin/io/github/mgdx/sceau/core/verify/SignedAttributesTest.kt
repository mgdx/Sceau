package io.github.mgdx.sceau.core.verify

import io.github.mgdx.sceau.core.reading.ChipAuthenticationMapping
import io.github.mgdx.sceau.core.reading.PaceCamEvidence
import io.github.mgdx.sceau.core.report.CheckDetail
import io.github.mgdx.sceau.core.report.CheckStatus
import io.github.mgdx.sceau.testchip.TestCrypto
import io.github.mgdx.sceau.testchip.TestKeyType
import io.github.mgdx.sceau.testchip.TestPki
import io.github.mgdx.sceau.testchip.TestSod
import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.ASN1ObjectIdentifier
import org.bouncycastle.asn1.DERSet
import org.bouncycastle.asn1.cms.CMSObjectIdentifiers
import org.bouncycastle.asn1.cms.ContentInfo
import org.bouncycastle.asn1.cms.SignedData
import org.bouncycastle.asn1.icao.ICAOObjectIdentifiers
import org.bouncycastle.cms.CMSProcessableByteArray
import org.bouncycastle.cms.CMSSignedData
import org.bouncycastle.cms.CMSSignedDataGenerator
import org.bouncycastle.cms.jcajce.JcaSignerInfoGeneratorBuilder
import org.bouncycastle.cms.jcajce.JcaSimpleSignerInfoVerifierBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.bouncycastle.operator.jcajce.JcaDigestCalculatorProviderBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Audit V40: ICAO 9303-10 requires signed attributes (messageDigest, contentType) in the SOD
 * SignerInfo; a SOD signed directly over its content, which BouncyCastle accepts, is malformed.
 * Same rule for EF.CardSecurity, which is verified like the SOD.
 */
class SignedAttributesTest {
    private val pki = TestPki(TestKeyType.EC, seed = 40_404L)

    /** CMS SignedData of [content] signed by the DS, with ([direct] false) or without signed attributes. */
    private fun signed(
        contentType: ASN1ObjectIdentifier,
        content: ByteArray,
        direct: Boolean,
    ): ByteArray {
        val provider = TestCrypto.provider
        val signer = JcaContentSignerBuilder(pki.ds.keyType.signatureAlgorithm).setProvider(provider).build(pki.ds.privateKey)
        val signerInfo =
            JcaSignerInfoGeneratorBuilder(JcaDigestCalculatorProviderBuilder().setProvider(provider).build())
                .setDirectSignature(direct)
                .build(signer, pki.ds.holder)
        val generator = CMSSignedDataGenerator()
        generator.addSignerInfoGenerator(signerInfo)
        generator.addCertificate(pki.ds.holder)
        if (!direct) return generator.generate(CMSProcessableByteArray(contentType, content), true).encoded
        // Since 1.87, BouncyCastle only signs without attributes for id-data (RFC 5652 §5.3). The
        // signature covers the content alone: it stays valid once the content type is replaced.
        val data = SignedData.getInstance(generator.generate(CMSProcessableByteArray(content), true).toASN1Structure().content)
        val retyped =
            SignedData(
                data.digestAlgorithms,
                ContentInfo(contentType, data.encapContentInfo.content),
                data.certificates,
                data.crLs,
                data.signerInfos,
            )
        val encoded = ContentInfo(CMSObjectIdentifiers.signedData, retyped).encoded
        assertTrue("direct signature must stay valid", directSignatureVerifies(encoded))
        return encoded
    }

    /** True if BouncyCastle itself accepts [cms]: only Sceau's rule can then reject it. */
    private fun directSignatureVerifies(cms: ByteArray): Boolean {
        val signer = CMSSignedData(cms).signerInfos.signers.single()
        val verifier = JcaSimpleSignerInfoVerifierBuilder().setProvider(TestCrypto.provider).build(pki.ds.holder)
        return signer.signedAttributes == null && signer.verify(verifier)
    }

    /** SOD of the dummy document, re-signed with or without signed attributes. */
    private fun verifySod(direct: Boolean): PassiveAuthResult {
        val document = pki.document()
        val original = CMSSignedData(Tlv.value(document.sod, TestSod.SOD_TAG))
        val content = original.signedContent.content as ByteArray
        val sod = TestSod.tlv(TestSod.SOD_TAG, signed(ICAOObjectIdentifiers.id_icao_ldsSecurityObject, content, direct))
        return PassiveAuthentication.verify(
            sod = sod,
            dataGroups = document.dataGroups,
            trustStore = pki.trustStore(pki.oldCsca),
            dateOfIssue = document.dateOfIssue,
            dateOfExpiry = document.dateOfExpiry,
            documentCode = document.documentCode,
        )
    }

    @Test
    fun `SOD with signed attributes - OK`() {
        val result = verifySod(direct = false)

        assertEquals(CheckStatus.OK, result.sodSignature.status)
        assertEquals(CheckStatus.OK, result.certificateChain.status)
    }

    @Test
    fun `SOD signed without attributes - malformed`() {
        val result = verifySod(direct = true)

        assertEquals(CheckStatus.FAILED, result.sodSignature.status)
        assertEquals(CheckDetail.Error("SOD_MALFORMED"), result.sodSignature.detail)
    }

    @Test
    fun `EF CardSecurity signed without attributes - malformed`() {
        val content = DERSet(ASN1Integer(1)).encoded
        val cardSecurity = signed(ASN1ObjectIdentifier("0.4.0.127.0.7.3.2.1"), content, direct = true)
        val evidence = PaceCamEvidence(byteArrayOf(1), pki.generateEc(TestPki.CURVE).public, cardSecurity)

        val result = ChipAuthenticationMapping.verify(evidence, pki.trustStore(pki.oldCsca), null, CheckStatus.OK, null)

        assertEquals(CheckStatus.FAILED, result.check.status)
        assertEquals(CheckDetail.Error("VERIFY_CHIP-CAM-CARD_SECURITY_MALFORMED"), result.check.detail)
    }
}
